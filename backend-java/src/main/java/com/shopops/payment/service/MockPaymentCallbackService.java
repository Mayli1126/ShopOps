package com.shopops.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderRow;
import com.shopops.payment.adapter.MockPaymentAdapter;
import com.shopops.payment.adapter.PaymentAdapter;
import com.shopops.payment.adapter.PaymentAdapterRegistry;
import com.shopops.payment.dto.MockPaymentCallbackRequest;
import com.shopops.payment.dto.MockPaymentCallbackResponse;
import com.shopops.payment.dto.PaymentCallbackAck;
import com.shopops.payment.repository.PaymentRepository;
import com.shopops.payment.repository.PaymentRows.PaymentRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

/**
 * Dev/test-only mock callback trigger. Generates a D5-signed callback for the order's current
 * PENDING payment and dispatches it through the real PaymentCallbackProcessor (signature, window,
 * idempotency, state machine, inventory, Outbox, audit). The secret/signature/raw body never leave
 * this service.
 */
@Service
public class MockPaymentCallbackService {
    private static final Logger log = LoggerFactory.getLogger(MockPaymentCallbackService.class);

    private final PaymentFeatureGuard featureGuard;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentAdapterRegistry adapterRegistry;
    private final PaymentCallbackProcessor callbackProcessor;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final ObjectMapper objectMapper;

    public MockPaymentCallbackService(PaymentFeatureGuard featureGuard,
                                      OrderRepository orderRepository,
                                      PaymentRepository paymentRepository,
                                      PaymentAdapterRegistry adapterRegistry,
                                      PaymentCallbackProcessor callbackProcessor,
                                      HttpIdempotencyCoordinator idempotencyCoordinator,
                                      ObjectMapper objectMapper) {
        this.featureGuard = featureGuard;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.adapterRegistry = adapterRegistry;
        this.callbackProcessor = callbackProcessor;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.objectMapper = objectMapper;
    }

    public MockPaymentCallbackResponse trigger(String userId, String orderId, String idempotencyKey,
                                               MockPaymentCallbackRequest request) {
        if (!featureGuard.isMockTriggerEnabled()) {
            throw new ApiException(ErrorCode.NOT_FOUND, "资源不存在");
        }
        PaymentSupport.validateIdempotencyKey(idempotencyKey);
        if (!PaymentSupport.isUuid(orderId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        String outcome = normalizeOutcome(request == null ? null : request.outcome());
        String scope = "POST:/api/mall/orders/" + orderId + "/pay/mock-callback:" + userId;
        String requestHash = PaymentSupport.sha256Hex("{\"outcome\":\"" + outcome + "\"}");
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                null, scope, idempotencyKey, requestHash, "PAYMENT");
        if (claim.replay()) {
            return parseReplay(claim.responseBodyJson());
        }
        try {
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            OrderRow order = orderRepository.findOwnedById(orderId, userId)
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
            if (!"PENDING_PAYMENT".equals(order.status())) {
                throw new ApiException(ErrorCode.ORDER_NOT_PAYABLE, "当前订单状态不可支付",
                        Map.of("status", order.status()));
            }
            if (!order.paymentDeadlineAt().isAfter(now)) {
                throw new ApiException(ErrorCode.PAYMENT_TIMEOUT, ErrorCode.PAYMENT_TIMEOUT.description());
            }
            PaymentRow payment = paymentRepository.findByOrderId(orderId).orElseThrow(() ->
                    new ApiException(ErrorCode.PAYMENT_NOT_ALLOWED, "尚未发起支付"));
            if (!"PENDING".equals(payment.status())) {
                throw new ApiException(ErrorCode.PAYMENT_NOT_ALLOWED, "当前支付状态不可模拟回调",
                        Map.of("status", payment.status()));
            }
            PaymentAdapter adapter = adapterRegistry.find("mock").orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "资源不存在"));
            if (!(adapter instanceof MockPaymentAdapter mockAdapter)) {
                throw new ApiException(ErrorCode.NOT_FOUND, "资源不存在");
            }
            String callbackId = UuidV7.nextString();
            String timestamp = String.valueOf(now.toEpochSecond(ZoneOffset.UTC));
            byte[] rawBody = buildRawBody(callbackId, outcome, payment, order, now);
            String signature = mockAdapter.signCallback(timestamp, callbackId, rawBody);
            PaymentCallbackAck ack = callbackProcessor.handle("mock", callbackId, timestamp, signature,
                    rawBody, now);
            String ackOutcome = ack.outcome();
            if ("DUPLICATE".equals(ackOutcome)) {
                ackOutcome = "PROCESSED";
            }
            if (!"PROCESSED".equals(ackOutcome) && !"PAYMENT_EXCEPTION".equals(ackOutcome)) {
                ackOutcome = "PAYMENT_EXCEPTION";
            }
            MockPaymentCallbackResponse response = new MockPaymentCallbackResponse(
                    callbackId,
                    orderId,
                    payment.id(),
                    payment.attemptNo(),
                    ack.paymentStatus() == null ? payment.status() : ack.paymentStatus(),
                    ack.orderStatus() == null ? order.status() : ack.orderStatus(),
                    ackOutcome,
                    ack.reason());
            try {
                idempotencyCoordinator.complete(scope, idempotencyKey, 200, response,
                        "PAYMENT", payment.id());
            } catch (RuntimeException ex) {
                log.warn("Failed to complete mock callback idempotency record: {}",
                        ex.getClass().getSimpleName());
            }
            return response;
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private byte[] buildRawBody(String callbackId, String outcome, PaymentRow payment, OrderRow order,
                                LocalDateTime now) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("event_id", callbackId);
        root.put("event_type", "SUCCESS".equals(outcome) ? "payment.succeeded" : "payment.failed");
        root.put("occurred_at", PaymentSupport.isoInstant(now));
        root.put("provider", "mock");
        ObjectNode payload = root.putObject("payload");
        payload.put("order_id", order.id());
        payload.put("attempt_no", payment.attemptNo());
        payload.put("amount_cents", payment.amountCents());
        payload.put("payment_id", payment.id());
        payload.put("external_payment_no", payment.externalPaymentNo());
        if ("FAILED".equals(outcome)) {
            payload.put("failure_reason", "MOCK_FAILED");
        }
        try {
            return objectMapper.writeValueAsBytes(root);
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to build mock callback body");
        }
    }

    private static String normalizeOutcome(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "outcome 不能为空",
                    Map.of("field", "outcome"));
        }
        String value = raw.trim();
        if (!"SUCCESS".equals(value) && !"FAILED".equals(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "outcome 仅支持 SUCCESS/FAILED",
                    Map.of("field", "outcome", "allowed", "SUCCESS,FAILED"));
        }
        return value;
    }

    private MockPaymentCallbackResponse parseReplay(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Stored idempotent response is empty");
        }
        try {
            return objectMapper.readValue(bodyJson, MockPaymentCallbackResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to read stored mock response");
        }
    }
}
