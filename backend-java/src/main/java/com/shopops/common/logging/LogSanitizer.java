package com.shopops.common.logging;

/**
 * Small utility for masking sensitive values before logging. It is intentionally conservative:
 * callers must never log raw passwords, tokens, JWTs, full addresses or phone numbers.
 */
public final class LogSanitizer {
    private LogSanitizer() {
    }

    public static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return "***";
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    public static String maskToken(String token) {
        if (token == null || token.isBlank()) {
            return "***";
        }
        return "***";
    }
}
