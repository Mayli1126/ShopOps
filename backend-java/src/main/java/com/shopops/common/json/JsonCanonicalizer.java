package com.shopops.common.json;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Controlled RFC 8785 (JCS) canonicalizer for T11 approval params.
 *
 * Supported JSON values are null, boolean, string, integer (Int/Long/BigInteger), array and
 * object. Floating point values are rejected because approval params are money/version/id based
 * and exact decimal canonicalization is intentionally out of scope (D21 Q9).
 */
public final class JsonCanonicalizer {
    private static final ObjectMapper STRICT_READER = JsonMapper.builder()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .build();

    private JsonCanonicalizer() {
    }

    public static JsonNode readStrict(String json) {
        try {
            return STRICT_READER.readTree(json);
        } catch (Exception ex) {
            throw new IllegalArgumentException("JSON parse failed (strict duplicate detection): "
                    + ex.getMessage(), ex);
        }
    }

    public static String canonicalize(JsonNode node) {
        StringBuilder out = new StringBuilder();
        append(node, out);
        return out.toString();
    }

    private static void append(JsonNode node, StringBuilder out) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            out.append("null");
            return;
        }
        if (node.isBoolean()) {
            out.append(node.booleanValue() ? "true" : "false");
            return;
        }
        if (node.isTextual()) {
            appendString(node.textValue(), out);
            return;
        }
        if (node.isIntegralNumber()) {
            BigInteger value = node.bigIntegerValue();
            out.append(value.toString());
            return;
        }
        if (node.isNumber()) {
            throw new IllegalArgumentException("Floating point numbers are not supported in approval params");
        }
        if (node.isArray()) {
            out.append('[');
            for (int i = 0; i < node.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                append(node.get(i), out);
            }
            out.append(']');
            return;
        }
        if (node.isObject()) {
            List<Map.Entry<String, JsonNode>> fields = new ArrayList<>();
            Iterator<Map.Entry<String, JsonNode>> iterator = node.fields();
            while (iterator.hasNext()) {
                fields.add(iterator.next());
            }
            fields.sort(Comparator.comparing(Map.Entry::getKey));
            out.append('{');
            for (int i = 0; i < fields.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                Map.Entry<String, JsonNode> entry = fields.get(i);
                appendString(entry.getKey(), out);
                out.append(':');
                append(entry.getValue(), out);
            }
            out.append('}');
            return;
        }
        throw new IllegalArgumentException("Unsupported JSON node type: " + node.getNodeType());
    }

    private static void appendString(String value, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < value.length(); ) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(i + 1))) {
                    throw new IllegalArgumentException("Unpaired high surrogate in JSON string");
                }
                out.append(c).append(value.charAt(i + 1));
                i += 2;
                continue;
            }
            if (Character.isLowSurrogate(c)) {
                throw new IllegalArgumentException("Unpaired low surrogate in JSON string");
            }
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\t' -> out.append("\\t");
                case '\n' -> out.append("\\n");
                case '\f' -> out.append("\\f");
                case '\r' -> out.append("\\r");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
            i++;
        }
        out.append('"');
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static String sha256Hex(JsonNode node) {
        return sha256Hex(canonicalize(node));
    }
}
