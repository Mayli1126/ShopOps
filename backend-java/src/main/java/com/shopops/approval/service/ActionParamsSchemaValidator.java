package com.shopops.approval.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Lightweight JSON Schema validator for the exact Action Registry subset (D21 Q9). Unsupported
 * keywords fail at startup so schemas can never be silently ignored.
 */
@Component
public class ActionParamsSchemaValidator {
    private static final Set<String> SUPPORTED_KEYWORDS = Set.of(
            "type", "properties", "required", "additionalProperties", "items", "minItems",
            "minProperties", "enum", "minimum", "pattern", "format", "allOf", "if", "then",
            "description");
    private static final Set<String> SUPPORTED_TYPES = Set.of(
            "object", "array", "string", "integer", "boolean", "null");
    private static final Set<String> SUPPORTED_FORMATS = Set.of("uuid", "date-time");
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    public void validateSchema(JsonNode schema, String path) {
        if (schema == null || !schema.isObject()) {
            throw new IllegalStateException("Schema must be an object at " + path);
        }
        Iterator<String> names = schema.fieldNames();
        while (names.hasNext()) {
            String keyword = names.next();
            if (!SUPPORTED_KEYWORDS.contains(keyword)) {
                throw new IllegalStateException("Unsupported params_schema keyword '" + keyword
                        + "' at " + path);
            }
        }
        JsonNode type = schema.get("type");
        if (type != null) {
            if (type.isTextual()) {
                requireType(type.asText(), path);
            } else if (type.isArray() && !type.isEmpty()) {
                for (JsonNode item : type) {
                    if (!item.isTextual()) {
                        throw new IllegalStateException("type array must contain strings at " + path);
                    }
                    requireType(item.asText(), path);
                }
            } else {
                throw new IllegalStateException("Invalid type at " + path);
            }
        }
        JsonNode required = schema.get("required");
        if (required != null) {
            if (!required.isArray()) {
                throw new IllegalStateException("required must be an array at " + path);
            }
            for (JsonNode item : required) {
                if (!item.isTextual()) {
                    throw new IllegalStateException("required items must be strings at " + path);
                }
            }
        }
        JsonNode properties = schema.get("properties");
        if (properties != null) {
            if (!properties.isObject()) {
                throw new IllegalStateException("properties must be an object at " + path);
            }
            Iterator<Map.Entry<String, JsonNode>> fields = properties.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                validateSchema(field.getValue(), path + ".properties." + field.getKey());
            }
        }
        JsonNode additional = schema.get("additionalProperties");
        if (additional != null) {
            if (additional.isObject()) {
                validateSchema(additional, path + ".additionalProperties");
            } else if (!additional.isBoolean()) {
                throw new IllegalStateException("additionalProperties must be boolean or schema at " + path);
            }
        }
        JsonNode items = schema.get("items");
        if (items != null) {
            validateSchema(items, path + ".items");
        }
        for (String intKeyword : List.of("minItems", "minProperties")) {
            JsonNode node = schema.get(intKeyword);
            if (node != null && (!node.isIntegralNumber() || node.asInt() < 0)) {
                throw new IllegalStateException(intKeyword + " must be a non-negative integer at " + path);
            }
        }
        JsonNode minimum = schema.get("minimum");
        if (minimum != null && !minimum.isNumber()) {
            throw new IllegalStateException("minimum must be a number at " + path);
        }
        JsonNode enumNode = schema.get("enum");
        if (enumNode != null && !enumNode.isArray()) {
            throw new IllegalStateException("enum must be an array at " + path);
        }
        JsonNode pattern = schema.get("pattern");
        if (pattern != null) {
            if (!pattern.isTextual()) {
                throw new IllegalStateException("pattern must be a string at " + path);
            }
            try {
                Pattern.compile(pattern.asText());
            } catch (PatternSyntaxException ex) {
                throw new IllegalStateException("Invalid pattern at " + path, ex);
            }
        }
        JsonNode format = schema.get("format");
        if (format != null && (!format.isTextual() || !SUPPORTED_FORMATS.contains(format.asText()))) {
            throw new IllegalStateException("Unsupported format at " + path);
        }
        JsonNode description = schema.get("description");
        if (description != null && !description.isTextual()) {
            throw new IllegalStateException("description must be a string at " + path);
        }
        for (String composite : List.of("allOf")) {
            JsonNode node = schema.get(composite);
            if (node != null) {
                if (!node.isArray() || node.isEmpty()) {
                    throw new IllegalStateException(composite + " must be a non-empty array at " + path);
                }
                for (int i = 0; i < node.size(); i++) {
                    validateSchema(node.get(i), path + "." + composite + "[" + i + "]");
                }
            }
        }
        for (String conditional : List.of("if", "then")) {
            JsonNode node = schema.get(conditional);
            if (node != null) {
                validateSchema(node, path + "." + conditional);
            }
        }
    }

    public void validateOrThrow(JsonNode schema, JsonNode value, Set<String> optionalRootMissingFields,
                                String baseField) {
        List<Map<String, Object>> errors = new ArrayList<>();
        validateNode(schema, value, baseField, optionalRootMissingFields == null
                ? Set.of() : optionalRootMissingFields, true, errors);
        if (!errors.isEmpty()) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("field", errors.get(0).get("field"));
            details.put("reason", errors.get(0).get("message"));
            details.put("errors", errors);
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "参数校验失败", details);
        }
    }

    private void validateNode(JsonNode schema, JsonNode value, String path,
                              Set<String> optionalRootMissingFields, boolean root,
                              List<Map<String, Object>> errors) {
        if (schema == null || !schema.isObject()) {
            return;
        }
        JsonNode allOf = schema.get("allOf");
        if (allOf != null && allOf.isArray()) {
            for (JsonNode sub : allOf) {
                validateNode(sub, value, path, optionalRootMissingFields, root, errors);
            }
        }
        JsonNode conditionalIf = schema.get("if");
        JsonNode conditionalThen = schema.get("then");
        if (conditionalIf != null && conditionalThen != null) {
            List<Map<String, Object>> temp = new ArrayList<>();
            validateNode(conditionalIf, value, path, optionalRootMissingFields, root, temp);
            if (temp.isEmpty()) {
                validateNode(conditionalThen, value, path, optionalRootMissingFields, root, errors);
            }
        }
        JsonNode type = schema.get("type");
        if (type != null && !matchesType(type, value)) {
            addError(errors, path, "类型不匹配，期望 " + describeType(type));
            return;
        }
        if (value == null || value.isNull()) {
            return;
        }
        if (value.isTextual()) {
            String text = value.textValue();
            JsonNode enumNode = schema.get("enum");
            if (enumNode != null && enumNode.isArray()) {
                boolean found = false;
                for (JsonNode candidate : enumNode) {
                    if (candidate.isTextual() && candidate.asText().equals(text)) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    addError(errors, path, "取值不在枚举范围内");
                }
            }
            JsonNode pattern = schema.get("pattern");
            if (pattern != null && pattern.isTextual()
                    && !Pattern.compile(pattern.asText()).matcher(text).find()) {
                addError(errors, path, "格式不符合模式");
            }
            JsonNode format = schema.get("format");
            if (format != null && format.isTextual()) {
                if ("uuid".equals(format.asText()) && !UUID_PATTERN.matcher(text).matches()) {
                    addError(errors, path, "必须为合法 UUID");
                } else if ("date-time".equals(format.asText()) && !isDateTime(text)) {
                    addError(errors, path, "必须为合法日期时间");
                }
            }
        } else if (value.isIntegralNumber()) {
            JsonNode minimum = schema.get("minimum");
            if (minimum != null && minimum.isNumber()
                    && value.bigIntegerValue().compareTo(minimum.bigIntegerValue()) < 0) {
                addError(errors, path, "小于最小值 " + minimum.asText());
            }
        } else if (value.isArray()) {
            JsonNode minItems = schema.get("minItems");
            if (minItems != null && value.size() < minItems.asInt()) {
                addError(errors, path, "数组长度不能小于 " + minItems.asInt());
            }
            JsonNode items = schema.get("items");
            if (items != null) {
                for (int i = 0; i < value.size(); i++) {
                    validateNode(items, value.get(i), path + "[" + i + "]",
                            optionalRootMissingFields, false, errors);
                }
            }
        } else if (value.isObject()) {
            JsonNode minProperties = schema.get("minProperties");
            if (minProperties != null && value.size() < minProperties.asInt()) {
                addError(errors, path, "对象字段数量不能小于 " + minProperties.asInt());
            }
            JsonNode properties = schema.get("properties");
            Set<String> known = new HashSet<>();
            if (properties != null && properties.isObject()) {
                Iterator<String> names = properties.fieldNames();
                while (names.hasNext()) {
                    known.add(names.next());
                }
            }
            JsonNode required = schema.get("required");
            if (required != null && required.isArray()) {
                for (JsonNode item : required) {
                    String key = item.asText();
                    if (!value.has(key)) {
                        if (root && optionalRootMissingFields.contains(key)) {
                            continue;
                        }
                        addError(errors, path == null || path.isEmpty() ? key : path + "." + key,
                                "缺少必填字段");
                    }
                }
            }
            if (properties != null && properties.isObject()) {
                Iterator<Map.Entry<String, JsonNode>> fields = properties.fields();
                while (fields.hasNext()) {
                    Map.Entry<String, JsonNode> field = fields.next();
                    if (value.has(field.getKey())) {
                        validateNode(field.getValue(), value.get(field.getKey()),
                                path == null || path.isEmpty() ? field.getKey()
                                        : path + "." + field.getKey(),
                                optionalRootMissingFields, false, errors);
                    }
                }
            }
            JsonNode additional = schema.get("additionalProperties");
            if (additional != null) {
                Iterator<String> names = value.fieldNames();
                while (names.hasNext()) {
                    String key = names.next();
                    if (known.contains(key)) {
                        continue;
                    }
                    String childPath = path == null || path.isEmpty() ? key : path + "." + key;
                    if (additional.isBoolean() && !additional.asBoolean()) {
                        addError(errors, childPath, "不允许的未知字段");
                    } else if (additional.isObject()) {
                        validateNode(additional, value.get(key), childPath,
                                optionalRootMissingFields, false, errors);
                    }
                }
            }
        }
    }

    private static boolean matchesType(JsonNode type, JsonNode value) {
        if (type.isTextual()) {
            return matchesSingleType(type.asText(), value);
        }
        if (type.isArray()) {
            for (JsonNode item : type) {
                if (item.isTextual() && matchesSingleType(item.asText(), value)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean matchesSingleType(String expected, JsonNode value) {
        return switch (expected) {
            case "object" -> value != null && value.isObject();
            case "array" -> value != null && value.isArray();
            case "string" -> value != null && value.isTextual();
            case "integer" -> value != null && value.isIntegralNumber();
            case "boolean" -> value != null && value.isBoolean();
            case "null" -> value == null || value.isNull();
            default -> false;
        };
    }

    private static String describeType(JsonNode type) {
        if (type.isTextual()) {
            return type.asText();
        }
        List<String> values = new ArrayList<>();
        for (JsonNode item : type) {
            values.add(item.asText());
        }
        return String.join("|", values);
    }

    private static boolean isDateTime(String text) {
        try {
            OffsetDateTime.parse(text);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private static void addError(List<Map<String, Object>> errors, String field, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("field", field);
        error.put("message", message);
        errors.add(error);
    }

    private static void requireType(String value, String path) {
        if (!SUPPORTED_TYPES.contains(value)) {
            throw new IllegalStateException("Unsupported type '" + value + "' at " + path);
        }
    }
}
