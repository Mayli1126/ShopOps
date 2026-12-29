package com.shopops.logistics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.trace.TraceContextScope;
import com.shopops.logistics.adapter.LogisticsAdapter;
import com.shopops.logistics.adapter.LogisticsAdapterRegistry;
import com.shopops.logistics.dto.LogisticsCallbackAck;
import com.shopops.logistics.repository.LogisticsRepository;
import com.shopops.logistics.repository.LogisticsRows.LogisticsRow;
import com.shopops.payment.service.PaymentConfigService;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

/**
 * Shared D5 logistics callback verifier used by the public callback controller and dev/test mock
 * event trigger. Verifies raw-body HMAC-SHA256, timestamp window (payment_callback_window_minutes,
 * D23 Q2), envelope/payload structure and tracking ownership before delegating to the transactional
 * LogisticsCallbackService.
 */
@Service
public class LogisticsCallbackProcessor {
    private final LogisticsAdapterRegistry adapterRegistry;
    private final LogisticsRepository logisticsRepository;
    private final PaymentConfigService paymentConfigService;
    private final LogisticsCallbackService callbackService;
    private final ObjectMapper objectMapper;

    public LogisticsCallbackProcessor(LogisticsAdapterRegistry adapterRegistry,
                                      LogisticsRepository logisticsRepository,
                                      PaymentConfigService paymentConfigService,
                                      LogisticsCallbackService callbackService,
                                      ObjectMapper objectMapper) {
        this.adapterRegistry = adapterRegistry;
        this.logisticsRepository = logisticsRepository;
        this.paymentConfigService = paymentConfigService;
        this.callbackService = callbackService;
        this.objectMapper = objectMapper;
    }

    public LogisticsCallbackAck handle(String provider, String callbackId, String timestamp,
                                       String signature, byte[] rawBody) {
        return handle(provider, callbackId, timestamp, signature, rawBody,
                LocalDateTime.now(ZoneOffset.UTC));
    }

    public LogisticsCallbackAck handle(String provider, String callbackId, String timestamp,
                                       String signature, byte[] rawBody, LocalDateTime now) {
        try (TraceContextScope ignored = TraceContextScope.ensure("callback-logistics")) {
            return handleInScope(provider, callbackId, timestamp, signature, rawBody, now);
        }
    }

    private LogisticsCallbackAck handleInScope(String provider, String callbackId, String timestamp,
                                               String signature, byte[] rawBody, LocalDateTime now) {
        LogisticsAdapter adapter = adapterRegistry.require(provider);
        if (callbackId == null || callbackId.isBlank() || callbackId.length() > 128
                || timestamp == null || timestamp.isBlank()
                || signature == null || signature.isBlank()) {
            throw signatureInvalid();
        }
        Instant callbackInstant = LogisticsSupport.parseCallbackTimestamp(timestamp);
        if (callbackInstant == null) {
            throw signatureInvalid();
        }
        if (!adapter.verifyCallbackSignature(timestamp, callbackId, rawBody, signature)) {
            throw signatureInvalid();
        }
        JsonNode envelope = parseEnvelope(rawBody);
        String eventType = requiredText(envelope, "event_type");
        String eventCode = eventCodeFor(eventType);
        if (eventCode == null) {
            throw validation("event_type", "不支持的物流回调事件类型");
        }
        requiredText(envelope, "event_id");
        parseDateTime(requiredText(envelope, "occurred_at"), "occurred_at");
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
        String trackingNo = requiredText(payload, "tracking_no");
        if (trackingNo.length() > 128) {
            throw validation("payload.tracking_no", "tracking_no 长度不能超过 128");
        }
        Instant eventInstant = parseDateTime(requiredText(payload, "event_time"), "payload.event_time");
        JsonNode descriptionNode = payload.get("description");
        String rawDescription = null;
        if (descriptionNode != null && !descriptionNode.isNull()) {
            if (!descriptionNode.isTextual()) {
                throw validation("payload.description", "description 必须为字符串");
            }
            rawDescription = descriptionNode.asText();
            if (rawDescription.length() > 512) {
                throw validation("payload.description", "description 长度不能超过 512");
            }
        }
        LogisticsRow logistics = logisticsRepository.findByTrackingNo(trackingNo).orElseThrow(() ->
                new ApiException(ErrorCode.VALIDATION_ERROR, "未知物流单",
                        Map.of("field", "payload.tracking_no")));
        PaymentConfigService.PaymentConfig config = paymentConfigService.load(logistics.storeId());
        Duration diff = Duration.between(callbackInstant, now.toInstant(ZoneOffset.UTC)).abs();
        if (diff.compareTo(Duration.ofMinutes(config.callbackWindowMinutes())) > 0) {
            throw signatureInvalid();
        }
        VerifiedLogisticsCallback verified = new VerifiedLogisticsCallback(
                provider, callbackId, envelope.get("event_id").asText(), eventType, eventCode,
                trackingNo, eventInstant, LogisticsSupport.toUtcLocal(eventInstant),
                LogisticsSupport.sanitizeDescription(rawDescription));
        return callbackService.process(verified, now);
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

    private static Instant parseDateTime(String value, String field) {
        Instant instant = LogisticsSupport.parseDateTime(value);
        if (instant == null) {
            throw validation(field, "时间格式不合法");
        }
        return instant;
    }

    private static String eventCodeFor(String eventType) {
        return switch (eventType) {
            case "logistics.picked_up" -> "PICKED_UP";
            case "logistics.in_transit" -> "IN_TRANSIT";
            case "logistics.out_for_delivery" -> "OUT_FOR_DELIVERY";
            case "logistics.delivered" -> "DELIVERED";
            case "logistics.exception" -> "EXCEPTION";
            default -> null;
        };
    }

    private static ApiException validation(String field, String message) {
        return new ApiException(ErrorCode.VALIDATION_ERROR, message, Map.of("field", field));
    }

    private static ApiException signatureInvalid() {
        return new ApiException(ErrorCode.WEBHOOK_SIGNATURE_INVALID,
                ErrorCode.WEBHOOK_SIGNATURE_INVALID.description());
    }
}
