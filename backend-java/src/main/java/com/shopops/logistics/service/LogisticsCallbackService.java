package com.shopops.logistics.service;

import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.trace.TraceContextScope;
import com.shopops.logistics.dto.LogisticsCallbackAck;
import com.shopops.logistics.repository.LogisticsRepository;
import com.shopops.logistics.repository.LogisticsRows.LogisticsEventRow;
import com.shopops.logistics.repository.LogisticsRows.LogisticsRow;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Transactional logistics callback state machine (D23). Locks orders before logistics; records
 * events for out-of-order/ignored callbacks without regressing status; delivery drives
 * SHIPPED->DELIVERED; duplicate callback_id returns DUPLICATE without side effects.
 */
@Service
public class LogisticsCallbackService {
    private static final String SOURCE = "LOGISTICS_CALLBACK";

    private final OrderRepository orderRepository;
    private final LogisticsRepository logisticsRepository;
    private final OutboxEventService outboxEventService;
    private final SecurityAuditService securityAuditService;
    private final TransactionTemplate transactionTemplate;

    public LogisticsCallbackService(OrderRepository orderRepository,
                                    LogisticsRepository logisticsRepository,
                                    OutboxEventService outboxEventService,
                                    SecurityAuditService securityAuditService,
                                    PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.logisticsRepository = logisticsRepository;
        this.outboxEventService = outboxEventService;
        this.securityAuditService = securityAuditService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public LogisticsCallbackAck process(VerifiedLogisticsCallback callback, LocalDateTime now) {
        try (TraceContextScope ignored = TraceContextScope.ensure("callback-logistics")) {
            return transactionTemplate.execute(status -> processInTx(callback, now));
        }
    }

    private LogisticsCallbackAck processInTx(VerifiedLogisticsCallback callback, LocalDateTime now) {
        LogisticsRow initial = logisticsRepository.findByTrackingNo(callback.trackingNo())
                .orElseThrow(() -> validation("payload.tracking_no", "未知物流单"));
        OrderRow order = orderRepository.findByIdForUpdate(initial.orderId())
                .orElseThrow(() -> validation("payload.tracking_no", "物流单归属订单不存在"));
        LogisticsRow logistics = logisticsRepository.findByIdForUpdate(initial.id())
                .orElseThrow(() -> validation("payload.tracking_no", "未知物流单"));

        Optional<LogisticsEventRow> existingEvent =
                logisticsRepository.findEventByExternalEventId(callback.callbackId());
        if (existingEvent.isPresent()) {
            if (!logistics.id().equals(existingEvent.get().logisticsId())) {
                throw validation("X-Callback-Id", "回调事件 ID 已被其他物流单使用");
            }
            return ack(true, true, "DUPLICATE", callback, logistics, order,
                    LogisticsSupport.isoInstant(existingEvent.get().eventTime()), "DUPLICATE_CALLBACK");
        }

        LogisticsEventRow latest = logisticsRepository.findLatestEventByLogisticsId(logistics.id())
                .orElse(null);
        LocalDateTime latestTime = latest != null ? latest.eventTime()
                : (logistics.shippedAt() != null ? logistics.shippedAt() : logistics.createdAt());
        if (latestTime != null && callback.eventTime().isBefore(latestTime)) {
            insertEvent(callback, logistics, now);
            auditLogistics(logistics, "LOGISTICS_EVENT_OUT_OF_ORDER", Map.of("status", logistics.status()),
                    after(logistics, callback, latestTime, "OUT_OF_ORDER"));
            return ack(true, false, "OUT_OF_ORDER", callback, logistics, order,
                    LogisticsSupport.isoInstant(callback.eventTime()), "OUT_OF_ORDER_EVENT");
        }
        if (LogisticsSupport.STATUS_DELIVERED.equals(logistics.status())) {
            insertEvent(callback, logistics, now);
            auditLogistics(logistics, "LOGISTICS_EVENT_IGNORED", Map.of("status", logistics.status()),
                    after(logistics, callback, latestTime, "DELIVERED_TERMINAL"));
            return ack(true, false, "IGNORED", callback, logistics, order,
                    LogisticsSupport.isoInstant(callback.eventTime()), "DELIVERED_TERMINAL");
        }

        StatusDecision decision = decide(logistics.status(), callback.eventCode());
        if (decision.action() == Action.IGNORE) {
            insertEvent(callback, logistics, now);
            auditLogistics(logistics, "LOGISTICS_EVENT_IGNORED", Map.of("status", logistics.status()),
                    after(logistics, callback, latestTime, decision.reason()));
            return ack(true, false, "IGNORED", callback, logistics, order,
                    LogisticsSupport.isoInstant(callback.eventTime()), decision.reason());
        }
        if (decision.action() == Action.SAME) {
            insertEvent(callback, logistics, now);
            auditLogistics(logistics, "LOGISTICS_EVENT_RECORDED", Map.of("status", logistics.status()),
                    after(logistics, callback, latestTime, "STATUS_UNCHANGED"));
            return ack(true, false, "PROCESSED", callback, logistics, order,
                    LogisticsSupport.isoInstant(callback.eventTime()), null);
        }

        String oldStatus = logistics.status();
        String newStatus = decision.newStatus();
        int updated;
        if (LogisticsSupport.STATUS_DELIVERED.equals(newStatus)) {
            updated = logisticsRepository.markDelivered(logistics.id(), logistics.version(),
                    callback.eventTime(), now);
        } else {
            updated = logisticsRepository.updateStatus(logistics.id(), logistics.version(),
                    newStatus, now);
        }
        if (updated != 1) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "物流状态并发冲突");
        }
        insertEvent(callback, logistics, now);

        Map<String, Object> logisticsPayload = new LinkedHashMap<>();
        logisticsPayload.put("logistics_id", logistics.id());
        logisticsPayload.put("order_id", order.id());
        logisticsPayload.put("status", newStatus);
        logisticsPayload.put("event_time", LogisticsSupport.isoInstant(callback.eventTime()));
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "logistics.updated",
                logistics.storeId(), "LOGISTICS", logistics.id(), logistics.version() + 1,
                logisticsPayload, null));

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", oldStatus);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", newStatus);
        after.put("event_code", callback.eventCode());
        after.put("event_time", LogisticsSupport.isoInstant(callback.eventTime()));
        after.put("logistics_id", logistics.id());
        after.put("order_id", order.id());
        securityAuditService.recordStore(logistics.storeId(), "SYSTEM", null, SOURCE, "LOGISTICS",
                logistics.id(), "LOGISTICS_UPDATED", before, after);
        if (LogisticsSupport.STATUS_EXCEPTION.equals(newStatus)) {
            securityAuditService.recordStore(logistics.storeId(), "SYSTEM", null, SOURCE, "LOGISTICS",
                    logistics.id(), "LOGISTICS_EXCEPTION", before, after);
        }
        if (LogisticsSupport.STATUS_EXCEPTION.equals(oldStatus)
                && (LogisticsSupport.STATUS_DELIVERED.equals(newStatus)
                || "IN_TRANSIT".equals(newStatus))) {
            securityAuditService.recordStore(logistics.storeId(), "SYSTEM", null, SOURCE, "LOGISTICS",
                    logistics.id(), "LOGISTICS_EXCEPTION_RECOVERED", before, after);
        }

        String orderStatus = order.status();
        if (LogisticsSupport.STATUS_DELIVERED.equals(newStatus) && "SHIPPED".equals(order.status())) {
            int orderUpdated = orderRepository.markDelivered(order.id(), order.version(),
                    callback.eventTime(), now);
            if (orderUpdated != 1) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR, "订单签收状态并发冲突");
            }
            Map<String, Object> deliveredPayload = new LinkedHashMap<>();
            deliveredPayload.put("order_id", order.id());
            deliveredPayload.put("logistics_id", logistics.id());
            deliveredPayload.put("delivered_at", LogisticsSupport.isoInstant(callback.eventTime()));
            outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "order.delivered",
                    order.storeId(), "ORDER", order.id(), order.version() + 1, deliveredPayload, null));
            Map<String, Object> orderBefore = new LinkedHashMap<>();
            orderBefore.put("status", "SHIPPED");
            Map<String, Object> orderAfter = new LinkedHashMap<>();
            orderAfter.put("status", "DELIVERED");
            orderAfter.put("delivered_at", LogisticsSupport.isoInstant(callback.eventTime()));
            orderAfter.put("logistics_id", logistics.id());
            securityAuditService.recordStore(order.storeId(), "SYSTEM", null, SOURCE, "ORDER",
                    order.id(), "ORDER_DELIVERED", orderBefore, orderAfter);
            orderStatus = "DELIVERED";
        }
        return ack(true, false, "PROCESSED", callback, logistics, order,
                LogisticsSupport.isoInstant(callback.eventTime()), null, newStatus, orderStatus);
    }

    private void insertEvent(VerifiedLogisticsCallback callback, LogisticsRow logistics,
                             LocalDateTime now) {
        try {
            logisticsRepository.insertEventWithId(UuidV7.nextString(), logistics.storeId(),
                    logistics.id(), callback.eventCode(), callback.description(), callback.eventTime(),
                    callback.callbackId(), now);
        } catch (DataIntegrityViolationException ex) {
            throw validation("X-Callback-Id", "回调事件 ID 已被其他物流单使用");
        }
    }

    private void auditLogistics(LogisticsRow logistics, String action, Map<String, Object> before,
                                Map<String, Object> after) {
        securityAuditService.recordStore(logistics.storeId(), "SYSTEM", null, SOURCE, "LOGISTICS",
                logistics.id(), action, before, after);
    }

    private Map<String, Object> after(LogisticsRow logistics, VerifiedLogisticsCallback callback,
                                      LocalDateTime latestTime, String reason) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", logistics.status());
        after.put("event_code", callback.eventCode());
        after.put("event_time", LogisticsSupport.isoInstant(callback.eventTime()));
        after.put("latest_event_time", LogisticsSupport.isoInstant(latestTime));
        after.put("logistics_id", logistics.id());
        after.put("reason", reason);
        return after;
    }

    private LogisticsCallbackAck ack(boolean received, boolean duplicate, String outcome,
                                     VerifiedLogisticsCallback callback, LogisticsRow logistics,
                                     OrderRow order, String eventTime, String reason) {
        return ack(received, duplicate, outcome, callback, logistics, order, eventTime, reason,
                logistics.status(), order.status());
    }

    private LogisticsCallbackAck ack(boolean received, boolean duplicate, String outcome,
                                     VerifiedLogisticsCallback callback, LogisticsRow logistics,
                                     OrderRow order, String eventTime, String reason,
                                     String logisticsStatus, String orderStatus) {
        return new LogisticsCallbackAck(received, duplicate, outcome, callback.callbackId(),
                callback.trackingNo(), logistics.id(), order.id(), logisticsStatus,
                orderStatus, eventTime, reason);
    }

    private static StatusDecision decide(String currentStatus, String eventCode) {
        if ("EXCEPTION".equals(eventCode)) {
            if ("EXCEPTION".equals(currentStatus)) {
                return new StatusDecision(Action.SAME, null, "STATUS_UNCHANGED");
            }
            return new StatusDecision(Action.CHANGE, "EXCEPTION", null);
        }
        if ("STALLED".equals(currentStatus)) {
            if ("IN_TRANSIT".equals(eventCode) || "OUT_FOR_DELIVERY".equals(eventCode)
                    || "DELIVERED".equals(eventCode)) {
                return new StatusDecision(Action.CHANGE, eventCode, null);
            }
            return new StatusDecision(Action.IGNORE, null, "STATUS_NOT_ADVANCE");
        }
        if ("EXCEPTION".equals(currentStatus)) {
            if ("IN_TRANSIT".equals(eventCode) || "DELIVERED".equals(eventCode)) {
                return new StatusDecision(Action.CHANGE, eventCode, null);
            }
            return new StatusDecision(Action.IGNORE, null, "STATUS_NOT_ADVANCE");
        }
        int currentRank = rank(currentStatus);
        int targetRank = rank(eventCode);
        if (targetRank > currentRank) {
            return new StatusDecision(Action.CHANGE, eventCode, null);
        }
        if (targetRank == currentRank) {
            return new StatusDecision(Action.SAME, null, "STATUS_UNCHANGED");
        }
        return new StatusDecision(Action.IGNORE, null, "STATUS_REGRESSION");
    }

    private static int rank(String status) {
        return switch (status) {
            case "CREATED" -> 0;
            case "PICKED_UP" -> 1;
            case "IN_TRANSIT" -> 2;
            case "OUT_FOR_DELIVERY" -> 3;
            case "DELIVERED" -> 4;
            default -> -1;
        };
    }

    private static ApiException validation(String field, String message) {
        return new ApiException(ErrorCode.VALIDATION_ERROR, message, Map.of("field", field));
    }

    private enum Action { CHANGE, SAME, IGNORE }

    private record StatusDecision(Action action, String newStatus, String reason) {
    }
}
