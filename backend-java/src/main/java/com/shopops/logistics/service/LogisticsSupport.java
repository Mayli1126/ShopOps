package com.shopops.logistics.service;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.logging.LogSanitizer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Shared validation/time/PII helpers for T10 logistics/receipt/review APIs. */
public final class LogisticsSupport {
    public static final String PROVIDER_MOCK = "mock";
    public static final String SHIPMENT_ORIGINAL = "ORIGINAL";
    public static final String STATUS_CREATED = "CREATED";
    public static final String STATUS_DELIVERED = "DELIVERED";
    public static final String STATUS_STALLED = "STALLED";
    public static final String STATUS_EXCEPTION = "EXCEPTION";
    public static final Set<String> EVENT_CODES = Set.of(
            "CREATED", "PICKED_UP", "IN_TRANSIT", "OUT_FOR_DELIVERY", "DELIVERED", "STALLED", "EXCEPTION");
    public static final Set<String> MOCK_EVENT_CODES = Set.of(
            "PICKED_UP", "IN_TRANSIT", "OUT_FOR_DELIVERY", "DELIVERED", "EXCEPTION");
    private static final Pattern PHONE_PATTERN = Pattern.compile("(?<!\\d)(?:\\+?86[-\\s]?)?(1[3-9]\\d{9})(?!\\d)");
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    private LogisticsSupport() {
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

    public static Instant parseDateTime(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        try {
            return OffsetDateTime.parse(trimmed).toInstant();
        } catch (Exception ignored) {
            try {
                return Instant.parse(trimmed);
            } catch (Exception ignored2) {
                try {
                    return LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC);
                } catch (Exception ex) {
                    return null;
                }
            }
        }
    }

    public static LocalDateTime toUtcLocal(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    public static Instant parseCallbackTimestamp(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        try {
            if (value.matches("\\d{1,19}")) {
                return Instant.ofEpochSecond(Long.parseLong(value));
            }
            try {
                return OffsetDateTime.parse(value).toInstant();
            } catch (Exception ignored) {
                return Instant.parse(value);
            }
        } catch (Exception ex) {
            return null;
        }
    }

    public static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static String parseCallbackTimestampAsInstantString(String raw, Long epochSeconds) {
        return raw != null ? raw : String.valueOf(epochSeconds);
    }

    /** Mask phone/email PII in free-text carrier descriptions (never logs/returns secret/signature). */
    public static String sanitizeDescription(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        if (text.isEmpty()) {
            return null;
        }
        text = PHONE_PATTERN.matcher(text).replaceAll(match -> {
            String phone = match.group(1);
            return phone.substring(0, 3) + "****" + phone.substring(7);
        });
        text = EMAIL_PATTERN.matcher(text).replaceAll(match -> {
            String email = match.group();
            int at = email.indexOf('@');
            return at > 0 ? email.charAt(0) + "***" + email.substring(at) : "***";
        });
        text = LogSanitizer.sanitizeMessage(text);
        return text.length() > 512 ? text.substring(0, 512) : text;
    }

    public static String maskTrackingNo(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() <= 4) {
            return "***";
        }
        return "***" + trimmed.substring(trimmed.length() - 4);
    }
}
