package com.shopops.common.logging;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Small utility for masking sensitive values before logging. It is intentionally conservative:
 * callers must never log raw passwords, tokens, JWTs, full addresses or phone numbers.
 */
public final class LogSanitizer {
    private static final Pattern BEARER = Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]+");
    private static final Pattern JWT = Pattern.compile(
            "\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\b");
    private static final Pattern SECRET_KV = Pattern.compile(
            "(?i)\\b(password|passwd|secret|token|authorization|cookie|signature|api_key|apikey|"
                    + "private_key|access_token|refresh_token)\\s*[=:]\\s*([^\\s,;]+)");
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(1[3-9]\\d{9})(?!\\d)");
    private static final Pattern EMAIL = Pattern.compile(
            "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    private LogSanitizer() {
    }

    public static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return "***";
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    public static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return "***";
        }
        String trimmed = email.trim();
        int at = trimmed.indexOf('@');
        if (at <= 0 || at == trimmed.length() - 1) {
            return "***";
        }
        return trimmed.charAt(0) + "***@" + trimmed.substring(at + 1);
    }

    public static String maskToken(String token) {
        if (token == null || token.isBlank()) {
            return "***";
        }
        return "***";
    }

    /** Redacts common secret/PII patterns before writing a log or outbox error message. */
    public static String sanitizeMessage(String message) {
        if (message == null) {
            return null;
        }
        String sanitized = BEARER.matcher(message).replaceAll("Bearer ***");
        sanitized = JWT.matcher(sanitized).replaceAll("***");
        sanitized = SECRET_KV.matcher(sanitized).replaceAll(match ->
                Matcher.quoteReplacement(match.group(1) + "=***"));
        sanitized = PHONE.matcher(sanitized).replaceAll(match ->
                Matcher.quoteReplacement(maskPhone(match.group(1))));
        sanitized = EMAIL.matcher(sanitized).replaceAll(match ->
                Matcher.quoteReplacement(maskEmail(match.group())));
        return sanitized;
    }
}
