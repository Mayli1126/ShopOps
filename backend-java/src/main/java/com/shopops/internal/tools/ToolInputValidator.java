package com.shopops.internal.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Validates tool arguments against the frozen input_schema and rejects identity/authority fields. */
@Component
public class ToolInputValidator {
    private static final Set<String> RESERVED_KEYS = Set.of(
            "store_id", "user_id", "run_id", "role", "roles", "platform_role",
            "token", "delegation_token", "approval_id", "requester_user_id", "actor_user_id");

    public JsonNode validateOrThrow(JsonNode schema, JsonNode args) {
        JsonNode value = args == null || args.isNull() ? null : args;
        if (value == null) {
            throw invalid("$.args", "args 必须为对象");
        }
        rejectReserved(value, "$");
        validate(schema, value, "$");
        return value;
    }

    private void rejectReserved(JsonNode node, String path) {
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                if (RESERVED_KEYS.contains(entry.getKey())) {
                    throw invalid(path + "." + entry.getKey(), "不允许传入身份或权限字段");
                }
                rejectReserved(entry.getValue(), path + "." + entry.getKey());
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                rejectReserved(node.get(i), path + "[" + i + "]");
            }
        }
    }

    private void validate(JsonNode schema, JsonNode value, String path) {
        if (schema == null || !schema.isObject()) {
            return;
        }
        if (schema.has("anyOf")) {
            boolean matched = false;
            for (JsonNode option : schema.path("anyOf")) {
                try {
                    validate(option, value, path);
                    matched = true;
                    break;
                } catch (ApiException ignored) {
                    // try next schema option
                }
            }
            if (!matched) {
                throw invalid(path, "不满足 anyOf 约束");
            }
        }
        if (schema.has("type")) {
            if (!typeMatches(schema.get("type"), value)) {
                throw invalid(path, "类型不匹配，期望 " + schema.get("type"));
            }
        }
        if (value.isObject()) {
            JsonNode properties = schema.path("properties");
            JsonNode required = schema.path("required");
            if (required.isArray()) {
                for (JsonNode req : required) {
                    String name = req.asText();
                    if (!value.has(name) || value.get(name).isNull()) {
                        throw invalid(path + "." + name, "缺少必填字段");
                    }
                }
            }
            boolean closed = schema.has("additionalProperties")
                    && schema.get("additionalProperties").isBoolean()
                    && !schema.get("additionalProperties").asBoolean();
            Iterator<Map.Entry<String, JsonNode>> fields = value.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String name = entry.getKey();
                JsonNode propertySchema = properties.get(name);
                if (propertySchema == null) {
                    if (closed) {
                        throw invalid(path + "." + name, "不允许的字段");
                    }
                } else {
                    validate(propertySchema, entry.getValue(), path + "." + name);
                }
            }
            if (schema.has("minProperties") && value.size() < schema.get("minProperties").asInt()) {
                throw invalid(path, "对象字段数量不足");
            }
        }
        if (value.isArray()) {
            if (schema.has("minItems") && value.size() < schema.get("minItems").asInt()) {
                throw invalid(path, "数组元素数量不足");
            }
            if (schema.has("maxItems") && value.size() > schema.get("maxItems").asInt()) {
                throw invalid(path, "数组元素数量过多");
            }
            JsonNode items = schema.get("items");
            if (items != null) {
                for (int i = 0; i < value.size(); i++) {
                    validate(items, value.get(i), path + "[" + i + "]");
                }
            }
        }
        if (value.isTextual()) {
            String text = value.asText();
            JsonNode enumNode = schema.get("enum");
            if (enumNode != null && enumNode.isArray()) {
                boolean found = false;
                for (JsonNode allowed : enumNode) {
                    if (allowed.isTextual() && allowed.asText().equals(text)) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    throw invalid(path, "枚举值不在允许范围内");
                }
            }
            JsonNode format = schema.get("format");
            if (format != null && format.isTextual()) {
                validateFormat(format.asText(), text, path);
            }
        }
        if (value.isNumber()) {
            BigDecimal number = value.decimalValue();
            if (schema.has("minimum")
                    && number.compareTo(schema.get("minimum").decimalValue()) < 0) {
                throw invalid(path, "小于最小值");
            }
            if (schema.has("maximum")
                    && number.compareTo(schema.get("maximum").decimalValue()) > 0) {
                throw invalid(path, "大于最大值");
            }
        }
        if (value.isNull()) {
            JsonNode enumNode = schema.get("enum");
            if (enumNode != null && enumNode.isArray()) {
                boolean allowsNull = false;
                for (JsonNode allowed : enumNode) {
                    if (allowed.isNull()) {
                        allowsNull = true;
                        break;
                    }
                }
                if (!allowsNull) {
                    throw invalid(path, "不允许 null");
                }
            }
        }
    }

    private boolean typeMatches(JsonNode typeSpec, JsonNode value) {
        if (typeSpec.isArray()) {
            for (JsonNode option : typeSpec) {
                if (typeMatches(option, value)) {
                    return true;
                }
            }
            return false;
        }
        String type = typeSpec.asText();
        return switch (type) {
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "string" -> value.isTextual();
            case "integer" -> value.isIntegralNumber();
            case "number" -> value.isNumber();
            case "boolean" -> value.isBoolean();
            case "null" -> value.isNull();
            default -> true;
        };
    }

    private void validateFormat(String format, String value, String path) {
        switch (format) {
            case "uuid" -> {
                try {
                    UUID.fromString(value);
                } catch (IllegalArgumentException ex) {
                    throw invalid(path, "UUID 格式错误");
                }
            }
            case "date-time" -> {
                if (!isDateTime(value)) {
                    throw invalid(path, "date-time 格式错误");
                }
            }
            case "date" -> {
                try {
                    LocalDate.parse(value);
                } catch (DateTimeParseException ex) {
                    throw invalid(path, "date 格式错误");
                }
            }
            default -> {
                // no additional format constraints in frozen tool schemas
            }
        }
    }

    private boolean isDateTime(String value) {
        try {
            Instant.parse(value);
            return true;
        } catch (DateTimeParseException ignored) {
            // continue
        }
        try {
            OffsetDateTime.parse(value);
            return true;
        } catch (DateTimeParseException ignored) {
            // continue
        }
        try {
            LocalDateTime.parse(value);
            return true;
        } catch (DateTimeParseException ignored) {
            return false;
        }
    }

    private ApiException invalid(String field, String message) {
        return new ApiException(ErrorCode.VALIDATION_ERROR, message);
    }
}
