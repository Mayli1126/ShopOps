package com.shopops.aftersales.service;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Shared validation/format helpers for T12 refund/return/inspection APIs. */
public final class RefundSupport {
    public static final Set<String> CONSUMER_REFUND_TYPES = Set.of("REFUND_ONLY", "RETURN_REFUND");
    public static final Set<String> REFUND_TYPES = Set.of("REFUND_ONLY", "RETURN_REFUND", "COMPENSATION");
    public static final Set<String> STATUSES = Set.of(
            "PENDING_APPROVAL", "APPROVED", "AWAITING_RETURN", "INSPECTING", "REFUNDING",
            "SUCCEEDED", "FAILED", "REJECTED", "CANCELLED");
    public static final Set<String> REASON_CODES = Set.of(
            "BUYER_REMORSE", "QUALITY_ISSUE", "WRONG_ITEM", "LATE_DELIVERY", "MERCHANT_FAULT", "OTHER");
    public static final Set<String> FREIGHT_REFUND_REASONS = Set.of(
            "MERCHANT_FAULT", "WRONG_ITEM", "LATE_DELIVERY");
    public static final Set<String> OCCUPYING_STATUSES = Set.of(
            "PENDING_APPROVAL", "APPROVED", "AWAITING_RETURN", "INSPECTING", "REFUNDING", "SUCCEEDED");
    public static final Set<String> TERMINAL_FREE_STATUSES = Set.of("FAILED", "REJECTED", "CANCELLED");

    private RefundSupport() {
    }

    public static boolean isUuid(String value) {
        if (value == null || value.length() != 36) {
            return false;
        }
        try {
            UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    public static String requireUuid(String value, String field) {
        if (!isUuid(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Invalid UUID", Map.of("field", field));
        }
        return value;
    }

    public static String isoInstant(LocalDateTime value) {
        return value == null ? null : DateTimeFormatter.ISO_INSTANT.format(value.toInstant(ZoneOffset.UTC));
    }

    public static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    public static void validateIdempotencyKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 长度须为 8-128",
                    Map.of("field", "Idempotency-Key"));
        }
    }

    public static ApiException validation(String field, String message) {
        return new ApiException(ErrorCode.VALIDATION_ERROR, message, Map.of("field", field));
    }

    public static ApiException refundStateConflict(String message) {
        return new ApiException(ErrorCode.REFUND_STATE_CONFLICT, message);
    }

    public static ApiException refundNotEligible(String message) {
        return new ApiException(ErrorCode.REFUND_NOT_ELIGIBLE, message);
    }

    public static ApiException refundAmountExceeded(String message) {
        return new ApiException(ErrorCode.REFUND_AMOUNT_EXCEEDED, message);
    }
}
