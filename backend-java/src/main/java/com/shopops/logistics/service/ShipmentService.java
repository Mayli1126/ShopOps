package com.shopops.logistics.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.aftersales.repository.RefundQueryRepository;
import com.shopops.authz.StoreAuthzService;
import com.shopops.authz.StoreRole;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.logistics.adapter.LogisticsAdapter;
import com.shopops.logistics.adapter.LogisticsAdapterRegistry;
import com.shopops.logistics.config.LogisticsProperties;
import com.shopops.logistics.dto.LogisticsEventResponse;
import com.shopops.logistics.dto.LogisticsResponse;
import com.shopops.logistics.dto.ShipOrderRequest;
import com.shopops.logistics.repository.LogisticsRepository;
import com.shopops.logistics.repository.LogisticsRows.LogisticsRow;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderItemRow;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** T10 merchant shipping: PAID order -> SHIPPED + single ORIGINAL logistics + notification/Outbox/audit. */
@Service
public class ShipmentService {
    private static final String SOURCE = "OPS_API";
    private static final String DEFAULT_CARRIER = "MOCK";

    private final OrderRepository orderRepository;
    private final LogisticsRepository logisticsRepository;
    private final RefundQueryRepository refundQueryRepository;
    private final LogisticsAdapterRegistry adapterRegistry;
    private final LogisticsProperties properties;
    private final LogisticsViewMapper viewMapper;
    private final OrderNotificationService notificationService;
    private final StoreAuthzService authzService;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final OutboxEventService outboxEventService;
    private final SecurityAuditService securityAuditService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public ShipmentService(OrderRepository orderRepository,
                           LogisticsRepository logisticsRepository,
                           RefundQueryRepository refundQueryRepository,
                           LogisticsAdapterRegistry adapterRegistry,
                           LogisticsProperties properties,
                           LogisticsViewMapper viewMapper,
                           OrderNotificationService notificationService,
                           StoreAuthzService authzService,
                           HttpIdempotencyCoordinator idempotencyCoordinator,
                           OutboxEventService outboxEventService,
                           SecurityAuditService securityAuditService,
                           ObjectMapper objectMapper,
                           PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.logisticsRepository = logisticsRepository;
        this.refundQueryRepository = refundQueryRepository;
        this.adapterRegistry = adapterRegistry;
        this.properties = properties;
        this.viewMapper = viewMapper;
        this.notificationService = notificationService;
        this.authzService = authzService;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.outboxEventService = outboxEventService;
        this.securityAuditService = securityAuditService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public LogisticsResponse ship(String userId, String storeId, String orderId,
                                  String idempotencyKey, ShipOrderRequest request) {
        LogisticsSupport.requireUuid(orderId, "id");
        LogisticSupportKey.validate(idempotencyKey);
        String carrier = normalizeCarrier(request == null ? null : request.carrier());
        if (!authzService.hasAnyRole(userId, storeId,
                List.of(StoreRole.STORE_ADMIN, StoreRole.OPS))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "当前角色无权发货");
        }
        String scope = "POST:/api/ops/orders/" + orderId + "/ship:" + userId;
        String requestHash = requestHash(carrier);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                storeId, scope, idempotencyKey, requestHash, "LOGISTICS");
        if (claim.replay()) {
            return parseStoredResponse(claim.responseBodyJson());
        }
        try {
            return transactionTemplate.execute(tx -> shipInTx(userId, storeId, orderId, carrier,
                    scope, idempotencyKey));
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private LogisticsResponse shipInTx(String userId, String storeId, String orderId, String carrier,
                                       String scope, String idempotencyKey) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        OrderRow order = orderRepository.findByIdForUpdate(orderId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
        if (!storeId.equals(order.storeId())) {
            securityAuditService.recordAccessDenied(order.storeId(), userId, SOURCE,
                    "CROSS_STORE_ACCESS_DENIED", "order_belongs_to_other_store", null);
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        if (!"PAID".equals(order.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "仅已支付订单可发货",
                    Map.of("status", order.status()));
        }
        if (refundQueryRepository.hasActiveRefund(orderId)) {
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", order.status());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("reason", "REFUND_IN_PROGRESS");
            securityAuditService.recordStoreIndependent(order.storeId(), "USER", userId, SOURCE,
                    "ORDER", orderId, "ORDER_SHIP_REFUSED", before, after);
            throw new ApiException(ErrorCode.REFUND_IN_PROGRESS, "订单存在进行中退款，不能发货");
        }
        if (logisticsRepository.findOriginalByOrderIdForUpdate(orderId).isPresent()) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "订单已存在原始物流单");
        }
        List<OrderItemRow> items = orderRepository.listOrderItems(orderId);
        LogisticsAdapter adapter = adapterRegistry.require(properties.getAdapter());
        LogisticsAdapter.ShipmentCreation creation = adapter.createShipment(
                new LogisticsAdapter.ShipmentCreateCommand(orderId, carrier,
                        items.stream().map(item -> new LogisticsAdapter.ShipmentItem(
                                item.id(), item.skuId(), item.quantity())).toList()));
        if (creation == null || creation.trackingNo() == null || creation.trackingNo().isBlank()
                || creation.trackingNo().length() > 128) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "物流适配器返回非法运单号");
        }
        int orderUpdated = orderRepository.markShipped(orderId, order.version(), now, now);
        if (orderUpdated != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "订单状态并发冲突");
        }
        String logisticsId = UuidV7.nextString();
        LogisticsRow logistics = new LogisticsRow(logisticsId, order.storeId(), orderId,
                LogisticsSupport.SHIPMENT_ORIGINAL, null, creation.trackingNo(), carrier,
                LogisticsSupport.STATUS_CREATED, now, null, 0L, now, now);
        logisticsRepository.insertLogistics(logistics);
        String eventId = UuidV7.nextString();
        String initialExternalEventId = "shipment-created:" + logisticsId;
        logisticsRepository.insertEventWithId(eventId, order.storeId(), logisticsId,
                "CREATED", "商家发货", now, initialExternalEventId, now);
        notificationService.writeOrderShipped(order, logistics, now);

        Map<String, Object> shippedPayload = new LinkedHashMap<>();
        shippedPayload.put("order_id", orderId);
        shippedPayload.put("logistics_id", logisticsId);
        shippedPayload.put("shipped_at", LogisticsSupport.isoInstant(now));
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "order.shipped",
                order.storeId(), "ORDER", orderId, order.version() + 1, shippedPayload, null));

        Map<String, Object> logisticsPayload = new LinkedHashMap<>();
        logisticsPayload.put("logistics_id", logisticsId);
        logisticsPayload.put("order_id", orderId);
        logisticsPayload.put("status", LogisticsSupport.STATUS_CREATED);
        logisticsPayload.put("event_time", LogisticsSupport.isoInstant(now));
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "logistics.updated",
                order.storeId(), "LOGISTICS", logisticsId, 0L, logisticsPayload, null));

        Map<String, Object> orderBefore = new LinkedHashMap<>();
        orderBefore.put("status", "PAID");
        Map<String, Object> orderAfter = new LinkedHashMap<>();
        orderAfter.put("status", "SHIPPED");
        orderAfter.put("shipped_at", LogisticsSupport.isoInstant(now));
        orderAfter.put("logistics_id", logisticsId);
        orderAfter.put("tracking_no", logistics.trackingNo());
        orderAfter.put("carrier", carrier);
        securityAuditService.recordStore(order.storeId(), "USER", userId, SOURCE, "ORDER", orderId,
                "ORDER_SHIPPED", orderBefore, orderAfter);
        Map<String, Object> logisticsAfter = new LinkedHashMap<>();
        logisticsAfter.put("order_id", orderId);
        logisticsAfter.put("logistics_id", logisticsId);
        logisticsAfter.put("status", LogisticsSupport.STATUS_CREATED);
        logisticsAfter.put("tracking_no", logistics.trackingNo());
        logisticsAfter.put("carrier", carrier);
        securityAuditService.recordStore(order.storeId(), "USER", userId, SOURCE, "LOGISTICS",
                logisticsId, "LOGISTICS_CREATED", null, logisticsAfter);

        List<LogisticsEventResponse> events = List.of(new LogisticsEventResponse(eventId,
                logisticsId, "CREATED", "商家发货", LogisticsSupport.isoInstant(now),
                LogisticsSupport.isoInstant(now)));
        LogisticsResponse response = new LogisticsResponse(logistics.id(), logistics.storeId(),
                logistics.orderId(), logistics.shipmentType(), logistics.reshipmentId(),
                logistics.trackingNo(), logistics.carrier(), logistics.status(),
                LogisticsSupport.isoInstant(logistics.shippedAt()),
                LogisticsSupport.isoInstant(logistics.deliveredAt()), events,
                LogisticsSupport.isoInstant(logistics.createdAt()),
                LogisticsSupport.isoInstant(logistics.updatedAt()), viewMapper.mockInfoForLogistics());
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                "LOGISTICS", logisticsId);
        return response;
    }

    private String requestHash(String carrier) {
        Map<String, Object> canonical = new TreeMap<>();
        canonical.put("carrier", carrier);
        try {
            return LogisticsSupport.sha256Hex(objectMapper.writeValueAsString(canonical));
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to hash ship request");
        }
    }

    private LogisticsResponse parseStoredResponse(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Stored idempotent response is empty");
        }
        try {
            return objectMapper.readValue(bodyJson, LogisticsResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to read stored logistics response");
        }
    }

    private static String normalizeCarrier(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_CARRIER;
        }
        String value = raw.trim();
        if (value.length() > 64) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "carrier 长度不能超过 64",
                    Map.of("field", "carrier"));
        }
        return value;
    }

    /** Nested helper avoids extra top-level classes. */
    private static final class LogisticSupportKey {
        static void validate(String key) {
            if (key == null || key.length() < 8 || key.length() > 128) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 长度须为 8-128",
                        Map.of("field", "Idempotency-Key"));
            }
        }
    }
}
