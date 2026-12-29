package com.shopops.aftersales.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.aftersales.dto.RefundResponse;
import com.shopops.aftersales.repository.RefundRepository;
import com.shopops.aftersales.repository.RefundRows.RefundRow;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.event.ProcessedEventService;
import com.shopops.common.id.UuidV7;
import com.shopops.common.logging.LogSanitizer;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.trace.TraceContextScope;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderRow;
import com.shopops.payment.dto.PaymentCallbackAck;
import com.shopops.payment.service.PaymentSupport;
import com.shopops.payment.spi.RefundCallbackExtension;
import com.shopops.promotion.service.CouponCheckoutService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * T12 verified refund callback state machine (D24): success/failure only from REFUNDING;
 * idempotent callback_id; business anomalies return REFUND_EXCEPTION + audit without state change;
 * refund success never changes Payment status; REFUND_ONLY full success restocks + cancels order.
 */
@Service
public class RefundCallbackServiceImpl implements RefundCallbackExtension {
    private static final String CONSUMER_PREFIX = "refund-callback:";

    private final OrderRepository orderRepository;
    private final RefundRepository refundRepository;
    private final RefundRestockService restockService;
    private final ProcessedEventService processedEventService;
    private final OutboxEventService outboxEventService;
    private final SecurityAuditService securityAuditService;
    private final CouponCheckoutService couponCheckoutService;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public RefundCallbackServiceImpl(OrderRepository orderRepository,
                                     RefundRepository refundRepository,
                                     RefundRestockService restockService,
                                     ProcessedEventService processedEventService,
                                     OutboxEventService outboxEventService,
                                     SecurityAuditService securityAuditService,
                                     CouponCheckoutService couponCheckoutService,
                                     JdbcTemplate jdbcTemplate,
                                     PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.refundRepository = refundRepository;
        this.restockService = restockService;
        this.processedEventService = processedEventService;
        this.outboxEventService = outboxEventService;
        this.securityAuditService = securityAuditService;
        this.couponCheckoutService = couponCheckoutService;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public boolean supports(String eventType) {
        return "refund.succeeded".equals(eventType) || "refund.failed".equals(eventType);
    }

    @Override
    public PaymentCallbackAck handle(String provider, String callbackId, JsonNode envelope,
                                     LocalDateTime now) {
        try (TraceContextScope ignored = TraceContextScope.ensure("callback-refund")) {
            RefundCallbackPayload payload = RefundCallbackPayload.parse(envelope.get("payload"));
            String eventType = envelope.get("event_type").asText();
            return transactionTemplate.execute(tx ->
                    processInTx(provider, callbackId, eventType, payload, now));
        }
    }

    private PaymentCallbackAck processInTx(String provider, String callbackId, String eventType,
                                           RefundCallbackPayload payload, LocalDateTime now) {
        OrderRow order = orderRepository.findByIdForUpdate(payload.orderId()).orElseThrow(() ->
                new ApiException(ErrorCode.VALIDATION_ERROR, "订单不存在",
                        Map.of("field", "payload.order_id")));
        RefundRow refund = refundRepository.findByIdForUpdate(payload.refundId()).orElseThrow(() ->
                new ApiException(ErrorCode.VALIDATION_ERROR, "退款单不存在",
                        Map.of("field", "payload.refund_id")));
        if (!order.id().equals(refund.orderId())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "退款单不属于该订单",
                    Map.of("field", "payload.refund_id"));
        }
        RefundRow byCallback = refundRepository.findByCallbackId(callbackId).orElse(null);
        if (byCallback != null && !byCallback.id().equals(refund.id())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "回调事件 ID 已被其他退款单使用",
                    Map.of("field", "X-Callback-Id"));
        }
        if (byCallback != null && byCallback.id().equals(refund.id())) {
            return duplicateAck(callbackId, order, refund);
        }
        if (refund.callbackId() != null && refund.callbackId().equals(callbackId)) {
            return duplicateAck(callbackId, order, refund);
        }
        String eventId = UUID.nameUUIDFromBytes(("refund-callback|" + provider + "|" + callbackId)
                .getBytes(StandardCharsets.UTF_8)).toString();
        String consumerName = CONSUMER_PREFIX + refund.id();
        if (!processedEventService.tryMarkProcessed(eventId, consumerName)) {
            return duplicateAck(callbackId, order, refund);
        }
        if (!"REFUNDING".equals(refund.status())) {
            return refundException(callbackId, order, refund, "REFUND_NOT_REFUNDING",
                    "退款单当前状态不可处理退款回调", now);
        }
        if (payload.amountCents() != refund.amountCents()) {
            return refundException(callbackId, order, refund, "AMOUNT_MISMATCH",
                    "回调金额与退款单金额不匹配", now);
        }
        if (refund.paymentRefundNo() == null
                || !refund.paymentRefundNo().equals(payload.paymentRefundNo())) {
            return refundException(callbackId, order, refund, "PAYMENT_REFUND_NO_MISMATCH",
                    "支付退款单号不匹配", now);
        }
        if ("refund.succeeded".equals(eventType)) {
            if ("REFUND_ONLY".equals(refund.refundType())) {
                if (!"PAID".equals(order.status()) || order.shippedAt() != null) {
                    return refundException(callbackId, order, refund, "ORDER_STATE_MISMATCH",
                            "仅退款成功时订单已不是未发货已支付状态", now);
                }
                if (order.refundedCents() + refund.amountCents() > order.payableCents()) {
                    return refundException(callbackId, order, refund, "REFUND_AMOUNT_EXCEEDED",
                            "退款金额超过订单可退上限", now);
                }
            } else if (order.refundedCents() + refund.amountCents() > order.payableCents()) {
                return refundException(callbackId, order, refund, "REFUND_AMOUNT_EXCEEDED",
                        "退款金额超过订单可退上限", now);
            }
            return processSuccess(callbackId, order, refund, payload, now);
        }
        return processFailure(callbackId, order, refund, payload, now);
    }

    private PaymentCallbackAck processSuccess(String callbackId, OrderRow order, RefundRow refund,
                                              RefundCallbackPayload payload, LocalDateTime now) {
        LocalDateTime completedAt = payload.completedAt() != null ? payload.completedAt() : now;
        int updated = refundRepository.markSucceeded(refund.id(), refund.version(), callbackId,
                payload.externalRefundNo(), completedAt, now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.REFUND_STATE_CONFLICT, "退款状态并发冲突");
        }
        String orderStatus = order.status();
        if ("REFUND_ONLY".equals(refund.refundType())) {
            int orderUpdated = orderRepository.markCancelledByFullRefund(order.id(), order.version(),
                    refund.amountCents(), "REFUND_ONLY_FULL", now);
            if (orderUpdated != 1) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "订单取消失败");
            }
            orderStatus = "CANCELLED";
            Map<String, Object> cancelledPayload = new LinkedHashMap<>();
            cancelledPayload.put("order_id", order.id());
            cancelledPayload.put("cancel_reason", "REFUND_ONLY_FULL");
            cancelledPayload.put("cancelled_at", RefundSupport.isoInstant(now));
            outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "order.cancelled",
                    order.storeId(), "ORDER", order.id(), order.version() + 1, cancelledPayload,
                    null));
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", order.status());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("status", "CANCELLED");
            after.put("cancel_reason", "REFUND_ONLY_FULL");
            after.put("refund_id", refund.id());
            after.put("amount_cents", refund.amountCents());
            securityAuditService.recordStore(order.storeId(), "SYSTEM", null,
                    RefundActionSupport.SOURCE_REFUND_CALLBACK, "ORDER", order.id(),
                    "ORDER_CANCELLED", before, after);
            restockService.restockOnce(refund, null, RefundActionSupport.SOURCE_REFUND_CALLBACK, now);
            couponCheckoutService.returnOnFullRefundInTx(order, now);
        } else {
            int orderUpdated = orderRepository.addRefundedCents(order.id(), order.version(),
                    refund.amountCents(), now);
            if (orderUpdated != 1) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "订单退款金额更新失败");
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("refunded_cents", order.refundedCents());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("refunded_cents", order.refundedCents() + refund.amountCents());
            after.put("refund_id", refund.id());
            after.put("amount_cents", refund.amountCents());
            securityAuditService.recordStore(order.storeId(), "SYSTEM", null,
                    RefundActionSupport.SOURCE_REFUND_CALLBACK, "ORDER", order.id(),
                    "ORDER_REFUNDED", before, after);
            if (!"COMPENSATION".equals(refund.refundType()) && allOrderItemsRefunded(order.id())) {
                couponCheckoutService.returnOnFullRefundInTx(order, now);
            }
        }
        Map<String, Object> payloadOut = new LinkedHashMap<>();
        payloadOut.put("refund_id", refund.id());
        payloadOut.put("order_id", refund.orderId());
        payloadOut.put("amount_cents", refund.amountCents());
        payloadOut.put("completed_at", RefundSupport.isoInstant(completedAt));
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "refund.succeeded",
                refund.storeId(), "REFUND", refund.id(), refund.version() + 1, payloadOut, null));

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", "REFUNDING");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("refund_id", refund.id());
        after.put("order_id", refund.orderId());
        after.put("refund_type", refund.refundType());
        after.put("status", "SUCCEEDED");
        after.put("amount_cents", refund.amountCents());
        after.put("callback_id", callbackId);
        after.put("payment_refund_no", refund.paymentRefundNo());
        if (payload.externalRefundNo() != null) {
            after.put("external_refund_no_masked", mask(payload.externalRefundNo()));
        }
        securityAuditService.recordStore(refund.storeId(), "SYSTEM", null,
                RefundActionSupport.SOURCE_REFUND_CALLBACK, "REFUND", refund.id(),
                "REFUND_SUCCEEDED", before, after);
        return new PaymentCallbackAck(true, false, "PROCESSED", callbackId, order.id(), null, null,
                null, orderStatus, null, refund.id(), "SUCCEEDED");
    }

    private boolean allOrderItemsRefunded(String orderId) {
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM order_items WHERE order_id = ?", Integer.class, orderId);
        if (total == null || total == 0) {
            return false;
        }
        Integer remaining = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM order_items oi WHERE oi.order_id = ? AND NOT EXISTS ("
                        + "SELECT 1 FROM refund_items ri JOIN refunds r ON r.id = ri.refund_id "
                        + "WHERE ri.order_item_id = oi.id AND r.status = 'SUCCEEDED' "
                        + "AND r.refund_type <> 'COMPENSATION')", Integer.class, orderId);
        return remaining != null && remaining == 0;
    }

    private PaymentCallbackAck processFailure(String callbackId, OrderRow order, RefundRow refund,
                                              RefundCallbackPayload payload, LocalDateTime now) {
        String failureReason = payload.failureReason() == null || payload.failureReason().isBlank()
                ? "REFUND_FAILED" : RefundSupport.truncate(payload.failureReason(), 512);
        int updated = refundRepository.markFailedFromRefunding(refund.id(), refund.version(),
                callbackId, failureReason, now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.REFUND_STATE_CONFLICT, "退款状态并发冲突");
        }
        String safeFailureReason = LogSanitizer.sanitizeMessage(failureReason);
        Map<String, Object> payloadOut = new LinkedHashMap<>();
        payloadOut.put("refund_id", refund.id());
        payloadOut.put("order_id", refund.orderId());
        payloadOut.put("failure_reason", safeFailureReason);
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "refund.failed",
                refund.storeId(), "REFUND", refund.id(), refund.version() + 1, payloadOut, null));
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", "REFUNDING");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("refund_id", refund.id());
        after.put("order_id", refund.orderId());
        after.put("refund_type", refund.refundType());
        after.put("status", "FAILED");
        after.put("amount_cents", refund.amountCents());
        after.put("callback_id", callbackId);
        after.put("failure_reason", RefundSupport.truncate(safeFailureReason, 256));
        securityAuditService.recordStore(refund.storeId(), "SYSTEM", null,
                RefundActionSupport.SOURCE_REFUND_CALLBACK, "REFUND", refund.id(),
                "REFUND_FAILED", before, after);
        return new PaymentCallbackAck(true, false, "PROCESSED", callbackId, order.id(), null, null,
                null, order.status(), null, refund.id(), "FAILED");
    }

    private PaymentCallbackAck refundException(String callbackId, OrderRow order, RefundRow refund,
                                               String code, String message, LocalDateTime now) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("refund_id", refund.id());
        after.put("order_id", order.id());
        after.put("status", refund.status());
        after.put("callback_id", callbackId);
        after.put("reason", code);
        securityAuditService.recordStore(order.storeId(), "SYSTEM", null,
                RefundActionSupport.SOURCE_REFUND_CALLBACK, "REFUND", refund.id(),
                "REFUND_CALLBACK_EXCEPTION", null, after);
        return new PaymentCallbackAck(true, false, "REFUND_EXCEPTION", callbackId, order.id(),
                null, null, null, order.status(), code + ": " + message, refund.id(),
                refund.status());
    }

    private PaymentCallbackAck duplicateAck(String callbackId, OrderRow order, RefundRow refund) {
        return new PaymentCallbackAck(true, true, "DUPLICATE", callbackId, order.id(), null, null,
                null, order.status(), "DUPLICATE_CALLBACK", refund.id(), refund.status());
    }

    private static String mask(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return PaymentSupport.maskExternalPaymentNo(value);
    }
}
