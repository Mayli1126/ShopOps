package com.shopops.logistics.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.logistics.repository.LogisticsRepository;
import com.shopops.logistics.repository.LogisticsRows.LogisticsRow;
import com.shopops.order.dto.OrderResponse;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderRow;
import com.shopops.order.service.OrderService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Confirm-receipt state machine (D23 Q6/Q13): SHIPPED fills delivered_at + order.delivered in the
 * same transaction before COMPLETED + order.completed; DELIVERED goes straight to COMPLETED; an
 * already COMPLETED order returns 200 current order for a fresh idempotency key. Logistics rows are
 * never modified here (callbacks own logistics state).
 */
@Service
public class OrderCompletionService {
    private static final String SOURCE = "MALL_API";

    private final OrderRepository orderRepository;
    private final LogisticsRepository logisticsRepository;
    private final OrderService orderService;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final OutboxEventService outboxEventService;
    private final SecurityAuditService securityAuditService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public OrderCompletionService(OrderRepository orderRepository,
                                  LogisticsRepository logisticsRepository,
                                  OrderService orderService,
                                  HttpIdempotencyCoordinator idempotencyCoordinator,
                                  OutboxEventService outboxEventService,
                                  SecurityAuditService securityAuditService,
                                  ObjectMapper objectMapper,
                                  PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.logisticsRepository = logisticsRepository;
        this.orderService = orderService;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.outboxEventService = outboxEventService;
        this.securityAuditService = securityAuditService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public Result confirmReceipt(String userId, String orderId, String idempotencyKey) {
        if (!LogisticsSupport.isUuid(orderId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        validateIdempotencyKey(idempotencyKey);
        String scope = "POST:/api/mall/orders/" + orderId + "/confirm-receipt:" + userId;
        String requestHash = LogisticsSupport.sha256Hex("{}");
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                null, scope, idempotencyKey, requestHash, "ORDER");
        if (claim.replay()) {
            OrderResponse replay = parseStoredResponse(claim.responseBodyJson());
            return new Result(replay, claim.responseStatus() == null ? 200 : claim.responseStatus());
        }
        try {
            OrderResponse response = transactionTemplate.execute(tx ->
                    confirmInTx(userId, orderId, scope, idempotencyKey));
            return new Result(response, 200);
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private OrderResponse confirmInTx(String userId, String orderId, String scope,
                                      String idempotencyKey) {
        OrderRow order = orderRepository.findOwnedByIdForUpdate(orderId, userId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        switch (order.status()) {
            case "COMPLETED" -> {
                OrderResponse response = orderService.getOrder(userId, orderId);
                idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                        "ORDER", orderId);
                return response;
            }
            case "DELIVERED" -> completeDeliveredOrder(order, now);
            case "SHIPPED" -> completeShippedOrder(order, now);
            default -> throw new ApiException(ErrorCode.STATE_CONFLICT, "当前订单状态不可确认收货",
                    Map.of("status", order.status()));
        }
        OrderResponse response = orderService.getOrder(userId, orderId);
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                "ORDER", orderId);
        return response;
    }

    private void completeShippedOrder(OrderRow order, LocalDateTime now) {
        int delivered = orderRepository.markDelivered(order.id(), order.version(), now, now);
        if (delivered != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "订单状态并发冲突");
        }
        String logisticsId = logisticsRepository.findOriginalByOrderId(order.id())
                .map(LogisticsRow::id).orElse(null);
        Map<String, Object> deliveredPayload = new LinkedHashMap<>();
        deliveredPayload.put("order_id", order.id());
        deliveredPayload.put("logistics_id", logisticsId);
        deliveredPayload.put("delivered_at", LogisticsSupport.isoInstant(now));
        deliveredPayload.put("source", "CONFIRM_RECEIPT");
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "order.delivered",
                order.storeId(), "ORDER", order.id(), order.version() + 1, deliveredPayload, null));
        Map<String, Object> deliveredBefore = new LinkedHashMap<>();
        deliveredBefore.put("status", "SHIPPED");
        Map<String, Object> deliveredAfter = new LinkedHashMap<>();
        deliveredAfter.put("status", "DELIVERED");
        deliveredAfter.put("delivered_at", LogisticsSupport.isoInstant(now));
        deliveredAfter.put("source", "CONFIRM_RECEIPT");
        securityAuditService.recordStore(order.storeId(), "USER", order.userId(), SOURCE, "ORDER",
                order.id(), "ORDER_DELIVERED", deliveredBefore, deliveredAfter);

        long nextVersion = order.version() + 1;
        int completed = orderRepository.markCompleted(order.id(), nextVersion, now, now);
        if (completed != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "订单状态并发冲突");
        }
        writeCompleted(order, now, nextVersion + 1);
    }

    private void completeDeliveredOrder(OrderRow order, LocalDateTime now) {
        int completed = orderRepository.markCompleted(order.id(), order.version(), now, now);
        if (completed != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "订单状态并发冲突");
        }
        writeCompleted(order, now, order.version() + 1);
    }

    private void writeCompleted(OrderRow order, LocalDateTime now, long aggregateVersion) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("order_id", order.id());
        payload.put("completed_at", LogisticsSupport.isoInstant(now));
        payload.put("source", "CONFIRM_RECEIPT");
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "order.completed",
                order.storeId(), "ORDER", order.id(), aggregateVersion, payload, null));
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", "DELIVERED");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", "COMPLETED");
        after.put("completed_at", LogisticsSupport.isoInstant(now));
        after.put("source", "CONFIRM_RECEIPT");
        securityAuditService.recordStore(order.storeId(), "USER", order.userId(), SOURCE, "ORDER",
                order.id(), "ORDER_COMPLETED", before, after);
    }

    private OrderResponse parseStoredResponse(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Stored idempotent response is empty");
        }
        try {
            return objectMapper.readValue(bodyJson, OrderResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to read stored order response");
        }
    }

    private static void validateIdempotencyKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 长度须为 8-128",
                    Map.of("field", "Idempotency-Key"));
        }
    }

    public record Result(OrderResponse order, int httpStatus) {
    }
}
