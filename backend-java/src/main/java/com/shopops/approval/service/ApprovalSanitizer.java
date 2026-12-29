package com.shopops.approval.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.shopops.common.logging.LogSanitizer;
import org.springframework.stereotype.Component;

import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * D21 Q8 response/audit/Outbox sanitization. Raw params stay in the DB for hash/execution; every
 * API response, approval event comment, audit snapshot and error message passes through here.
 */
@Component
public class ApprovalSanitizer {
    private static final List<String> SECRET_KEY_PARTS = List.of(
            "password", "passwd", "secret", "token", "authorization", "cookie",
            "api_key", "apikey", "access_key", "accesskey", "private_key", "privatekey", "prompt");
    private static final List<String> PHONE_KEY_PARTS = List.of("phone", "mobile", "tel");
    private static final List<String> MASKED_KEY_PARTS = List.of("id_card", "idcard", "recipient", "address");
    private static final Pattern PHONE_PATTERN = Pattern.compile("(?<!\\d)(1[3-9]\\d{9})(?!\\d)");
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    private static final Pattern STACK_LINE = Pattern.compile("^\\s*at\\s+.*$");

    private final ObjectMapper objectMapper;

    public ApprovalSanitizer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public JsonNode sanitizeJson(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isObject()) {
            ObjectNode copy = objectMapper.createObjectNode();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String key = entry.getKey();
                if (isSecretKey(key)) {
                    copy.set(key, TextNode.valueOf("***"));
                } else if (isPhoneKey(key)) {
                    JsonNode value = entry.getValue();
                    copy.set(key, TextNode.valueOf(value != null && value.isTextual()
                            ? maskPhone(value.asText()) : "***"));
                } else if (isEmailKey(key)) {
                    JsonNode value = entry.getValue();
                    copy.set(key, TextNode.valueOf(value != null && value.isTextual()
                            ? maskEmail(value.asText()) : "***"));
                } else if (isFullyMaskedKey(key)) {
                    copy.set(key, TextNode.valueOf("***"));
                } else {
                    copy.set(key, sanitizeJson(entry.getValue()));
                }
            }
            return copy;
        }
        if (node.isArray()) {
            ArrayNode copy = objectMapper.createArrayNode();
            for (JsonNode item : node) {
                copy.add(sanitizeJson(item));
            }
            return copy;
        }
        return node.deepCopy();
    }

    public String sanitizeText(String value) {
        return sanitizeText(value, 1024);
    }

    public String sanitizeText(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        StringBuilder cleaned = new StringBuilder();
        String[] lines = value.split("\\r?\\n");
        for (String line : lines) {
            if (STACK_LINE.matcher(line).matches()) {
                continue;
            }
            if (cleaned.length() > 0) {
                cleaned.append('\n');
            }
            cleaned.append(line);
        }
        String result = cleaned.toString();
        result = PHONE_PATTERN.matcher(result).replaceAll(match ->
                Matcher.quoteReplacement(maskPhone(match.group(1))));
        result = EMAIL_PATTERN.matcher(result).replaceAll(match ->
                Matcher.quoteReplacement(maskEmail(match.group())));
        result = LogSanitizer.sanitizeMessage(result);
        return truncate(result, maxLength);
    }

    public String sanitizeError(String value) {
        String cleaned = sanitizeText(value, 1024);
        if (cleaned == null) {
            return "EXECUTION_FAILED";
        }
        String trimmed = cleaned.trim();
        return trimmed.isEmpty() ? "EXECUTION_FAILED" : trimmed;
    }

    public static String maskPhone(String value) {
        if (value == null) {
            return "***";
        }
        String trimmed = value.trim();
        if (trimmed.length() < 7) {
            return "***";
        }
        return trimmed.substring(0, 3) + "****" + trimmed.substring(trimmed.length() - 4);
    }

    public static String maskEmail(String value) {
        if (value == null) {
            return "***";
        }
        String trimmed = value.trim();
        int at = trimmed.indexOf('@');
        if (at <= 0 || at == trimmed.length() - 1) {
            return "***";
        }
        return trimmed.charAt(0) + "***@" + trimmed.substring(at + 1);
    }

    public static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() > maxLength ? value.substring(0, maxLength) : value;
    }

    private static boolean isSecretKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        for (String part : SECRET_KEY_PARTS) {
            if (lower.contains(part)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPhoneKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        for (String part : PHONE_KEY_PARTS) {
            if (lower.contains(part)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isEmailKey(String key) {
        return key.toLowerCase(Locale.ROOT).contains("email");
    }

    private static boolean isFullyMaskedKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        for (String part : MASKED_KEY_PARTS) {
            if (lower.contains(part)) {
                return true;
            }
        }
        return false;
    }
}
