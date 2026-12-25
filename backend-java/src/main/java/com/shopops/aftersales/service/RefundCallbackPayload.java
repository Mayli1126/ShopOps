package com.shopops.aftersales.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/** D24 refund callback payload parser/validator. */
public record RefundCallbackPayload(
        String refundId,
        String orderId,
        long amountCents,
        String paymentRefundNo,
        String externalRefundNo,
        String failureReason,
        LocalDateTime completedAt) {

    public static RefundCallbackPayload parse(JsonNode payload) {
        if (payload == null || !payload.isObject()) {
            throw validation("payload", "payload 必须为对象");
        }
        String refundId = requiredUuid(payload, "refund_id");
        String orderId = requiredUuid(payload, "order_id");
        long amount = requiredAmount(payload, "amount_cents");
        String paymentRefundNo = requiredText(payload, "payment_refund_no", 128);
        String external = optionalText(payload, "external_refund_no", 128);
        String failureReason = optionalFailureReason(payload);
        LocalDateTime completedAt = optionalDateTime(payload, "completed_at");
        return new RefundCallbackPayload(refundId, orderId, amount, paymentRefundNo, external,
                failureReason, completedAt);
    }

    private static String requiredUuid(JsonNode payload, String field) {
        String value = requiredText(payload, field, 64);
        if (!RefundSupport.isUuid(value)) {
            throw validation("payload." + field, "字段必须为 UUID");
        }
        return value;
    }

    private static String requiredText(JsonNode payload, String field, int maxLength) {
        JsonNode node = payload.get(field);
        if (node == null || !node.isTextual() || node.asText().isBlank()) {
            throw validation("payload." + field, "缺少必填字段或类型错误");
        }
        String value = node.asText();
        if (value.length() > maxLength) {
            throw validation("payload." + field, "字段长度超出限制");
        }
        return value;
    }

    private static long requiredAmount(JsonNode payload, String field) {
        JsonNode node = payload.get(field);
        if (node == null || !node.isIntegralNumber() || node.asLong() < 0) {
            throw validation("payload." + field, "字段必须为非负整数");
        }
        return node.asLong();
    }

    private static String optionalText(JsonNode payload, String field, int maxLength) {
        JsonNode node = payload.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual() || node.asText().length() > maxLength) {
            throw validation("payload." + field, "字段类型或长度不合法");
        }
        String value = node.asText();
        return value.isBlank() ? null : value;
    }

    private static String optionalFailureReason(JsonNode payload) {
        JsonNode node = payload.get("failure_reason");
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual() || node.asText().length() > 512) {
            throw validation("payload.failure_reason", "字段类型或长度不合法");
        }
        String value = node.asText();
        return value.isBlank() ? null : value;
    }

    private static LocalDateTime optionalDateTime(JsonNode payload, String field) {
        JsonNode node = payload.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual() || node.asText().isBlank()) {
            throw validation("payload." + field, "时间格式不合法");
        }
        String value = node.asText().trim();
        try {
            return OffsetDateTime.parse(value).withOffsetSameInstant(ZoneOffset.UTC)
                    .toLocalDateTime();
        } catch (Exception ignored) {
            try {
                return LocalDateTime.ofInstant(Instant.parse(value), ZoneOffset.UTC);
            } catch (Exception ignored2) {
                try {
                    return LocalDateTime.parse(value);
                } catch (Exception ex) {
                    throw validation("payload." + field, "时间格式不合法");
                }
            }
        }
    }

    private static ApiException validation(String field, String message) {
        return new ApiException(ErrorCode.VALIDATION_ERROR, message,
                java.util.Map.of("field", field));
    }
}
