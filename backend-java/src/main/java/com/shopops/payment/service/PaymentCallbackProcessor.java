package com.shopops.payment.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.trace.TraceContextScope;
import com.shopops.aftersales.repository.RefundRepository;
import com.shopops.aftersales.service.RefundCallbackPayload;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderRow;
import com.shopops.payment.adapter.PaymentAdapter;
import com.shopops.payment.adapter.PaymentAdapterRegistry;
import com.shopops.payment.dto.PaymentCallbackAck;
import com.shopops.payment.repository.PaymentRepository;
import com.shopops.payment.spi.RefundCallbackExtension;
import org.springframework.stereotype.Service;

import java.util.List;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;

/**
 * Shared payment callback entry used by the public callback controller and the dev/test mock
 * trigger. Verifies D5 signature over the exact raw body, timestamp window, envelope schema and
 * event type before delegating business state changes to PaymentCallbackService.
 */
@Service
public class PaymentCallbackProcessor {
    private static final String EVENT_SUCCESS = "payment.succeeded";
    private static final String EVENT_FAILED = "payment.failed";

    private final PaymentAdapterRegistry adapterRegistry;
    private final PaymentConfigService paymentConfigService;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final RefundRepository refundRepository;
    private final List<RefundCallbackExtension> refundExtensions;
    private final PaymentCallbackService callbackService;
    private final ObjectMapper objectMapper;

    public PaymentCallbackProcessor(PaymentAdapterRegistry adapterRegistry,
                                    PaymentConfigService paymentConfigService,
                                    OrderRepository orderRepository,
                                    PaymentRepository paymentRepository,
                                    RefundRepository refundRepository,
                                    List<RefundCallbackExtension> refundExtensions,
                                    PaymentCallbackService callbackService,
                                    ObjectMapper objectMapper) {
        this.adapterRegistry = adapterRegistry;
        this.paymentConfigService = paymentConfigService;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
        this.refundExtensions = refundExtensions;
        this.callbackService = callbackService;
        this.objectMapper = objectMapper;
    }

    public PaymentCallbackAck handle(String provider, String callbackId, String timestamp,
                                     String signature, byte[] rawBody) {
        return handle(provider, callbackId, timestamp, signature, rawBody,
                LocalDateTime.now(ZoneOffset.UTC));
    }

    public PaymentCallbackAck handle(String provider, String callbackId, String timestamp,
                                     String signature, byte[] rawBody, LocalDateTime now) {
        try (TraceContextScope ignored = TraceContextScope.ensure("callback-payment")) {
            return handleInScope(provider, callbackId, timestamp, signature, rawBody, now);
        }
    }

    private PaymentCallbackAck handleInScope(String provider, String callbackId, String timestamp,
                                             String signature, byte[] rawBody, LocalDateTime now) {
        PaymentAdapter adapter = adapterRegistry.require(provider);
        if (callbackId == null || callbackId.isBlank() || callbackId.length() > 128
                || timestamp == null || timestamp.isBlank()
                || signature == null || signature.isBlank()) {
            throw signatureInvalid();
        }
        Instant callbackInstant = PaymentSupport.parseCallbackTimestamp(timestamp);
        if (callbackInstant == null) {
            throw signatureInvalid();
        }
        if (!adapter.verifyCallbackSignature(timestamp, callbackId, rawBody, signature)) {
            throw signatureInvalid();
        }
        JsonNode envelope = parseEnvelope(rawBody);
        String eventType = requiredText(envelope, "event_type");
        boolean refundEvent = "refund.succeeded".equals(eventType)
                || "refund.failed".equals(eventType);
        if (!refundEvent && !EVENT_SUCCESS.equals(eventType) && !EVENT_FAILED.equals(eventType)) {
            throw validation("event_type", "不支持的支付回调事件类型");
        }
        requiredText(envelope, "event_id");
        Instant occurredAt = parseOccurredAt(requiredText(envelope, "occurred_at"));
        JsonNode providerNode = envelope.get("provider");
        if (providerNode != null && !providerNode.isNull()) {
            if (!providerNode.isTextual() || !provider.equals(providerNode.asText())) {
                throw validation("provider", "provider 与路径不一致");
            }
        }
        JsonNode payload = envelope.get("payload");
        if (payload == null || !payload.isObject()) {
            throw validation("payload", "payload 必须为对象");
        }
        if (refundEvent) {
            return handleRefund(provider, callbackId, callbackInstant, eventType, envelope,
                    payload, now);
        }
        String orderId = PaymentSupport.requireUuid(requiredText(payload, "order_id"),
                "payload.order_id");
        int attemptNo = requiredPositiveInt(payload, "attempt_no", 1);
        long amountCents = requiredNonNegativeLong(payload, "amount_cents");
        String paymentId = optionalUuid(payload, "payment_id");
        String externalPaymentNo = optionalText(payload, "external_payment_no", 128);
        String failureReason = optionalFailureReason(payload);

        OrderRow order = orderRepository.findById(orderId).orElseThrow(() ->
                new ApiException(ErrorCode.VALIDATION_ERROR, "订单不存在",
                        Map.of("field", "payload.order_id")));
        PaymentConfigService.PaymentConfig config = paymentConfigService.load(order.storeId());
        Duration diff = Duration.between(callbackInstant, now.toInstant(ZoneOffset.UTC)).abs();
        if (diff.compareTo(Duration.ofMinutes(config.callbackWindowMinutes())) > 0) {
            throw signatureInvalid();
        }
        if (refundRepository.findByCallbackId(callbackId).isPresent()) {
            throw validation("X-Callback-Id", "回调事件 ID 已被其他退款单使用");
        }
        VerifiedPaymentCallback verified = new VerifiedPaymentCallback(
                provider, callbackId, envelope.get("event_id").asText(), eventType, occurredAt,
                orderId, attemptNo, amountCents, paymentId, externalPaymentNo, failureReason);
        return callbackService.process(verified, now);
    }

    private PaymentCallbackAck handleRefund(String provider, String callbackId,
                                            Instant callbackInstant, String eventType,
                                            JsonNode envelope, JsonNode payload, LocalDateTime now) {
        RefundCallbackPayload refundPayload = RefundCallbackPayload.parse(payload);
        OrderRow order = orderRepository.findById(refundPayload.orderId()).orElseThrow(() ->
                new ApiException(ErrorCode.VALIDATION_ERROR, "订单不存在",
                        Map.of("field", "payload.order_id")));
        PaymentConfigService.PaymentConfig config = paymentConfigService.load(order.storeId());
        Duration diff = Duration.between(callbackInstant, now.toInstant(ZoneOffset.UTC)).abs();
        if (diff.compareTo(Duration.ofMinutes(config.callbackWindowMinutes())) > 0) {
            throw signatureInvalid();
        }
        if (paymentRepository.findByCallbackId(callbackId).isPresent()) {
            throw validation("X-Callback-Id", "回调事件 ID 已被支付回调使用");
        }
        RefundCallbackExtension extension = refundExtensions.stream()
                .filter(ext -> ext.supports(eventType)).findFirst()
                .orElseThrow(() -> validation("event_type", "不支持的退款回调事件类型"));
        return extension.handle(provider, callbackId, envelope, now);
    }

    private JsonNode parseEnvelope(byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0) {
            throw validation("body", "回调体不能为空");
        }
        try {
            JsonNode node = objectMapper.readTree(rawBody);
            if (node == null || !node.isObject()) {
                throw validation("body", "回调体必须为 JSON 对象");
            }
            return node;
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw validation("body", "回调体 JSON 非法");
        }
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw validation(field, "缺少必填字段或类型错误");
        }
        return value.asText();
    }

    private static String optionalText(JsonNode node, String field, int maxLength) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual() || value.asText().isBlank() || value.asText().length() > maxLength) {
            throw validation(field, "字段类型或长度不合法");
        }
        return value.asText();
    }

    private static String optionalFailureReason(JsonNode node) {
        JsonNode value = node.get("failure_reason");
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw validation("failure_reason", "字段必须为字符串");
        }
        String text = value.asText();
        return text.isBlank() ? null : text;
    }

    private static String optionalUuid(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual() || !PaymentSupport.isUuid(value.asText())) {
            throw validation(field, "字段必须为 UUID");
        }
        return value.asText();
    }

    private static int requiredPositiveInt(JsonNode node, String field, int minimum) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber()) {
            throw validation(field, "字段必须为整数");
        }
        long number = value.longValue();
        if (number < minimum || number > Integer.MAX_VALUE) {
            throw validation(field, "字段超出范围");
        }
        return (int) number;
    }

    private static long requiredNonNegativeLong(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber()) {
            throw validation(field, "字段必须为整数");
        }
        long number = value.longValue();
        if (number < 0) {
            throw validation(field, "字段不能为负数");
        }
        return number;
    }

    private static Instant parseOccurredAt(String value) {
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (Exception ignored) {
            try {
                return Instant.parse(value);
            } catch (Exception ex) {
                throw validation("occurred_at", "时间格式不合法");
            }
        }
    }

    private static ApiException validation(String field, String message) {
        return new ApiException(ErrorCode.VALIDATION_ERROR, message,
                Map.of("field", field));
    }

    private static ApiException signatureInvalid() {
        return new ApiException(ErrorCode.WEBHOOK_SIGNATURE_INVALID,
                ErrorCode.WEBHOOK_SIGNATURE_INVALID.description());
    }
}
