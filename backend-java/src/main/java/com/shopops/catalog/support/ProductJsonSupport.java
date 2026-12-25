package com.shopops.catalog.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

/** Safe parsing for JSON columns read by T07 catalog APIs (malformed/missing -> null). */
@Component
public class ProductJsonSupport {
    private final ObjectMapper objectMapper;

    public ProductJsonSupport(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public JsonNode readArray(String json) {
        JsonNode node = readTree(json);
        return node != null && node.isArray() ? node : null;
    }

    public JsonNode readObject(String json) {
        JsonNode node = readTree(json);
        return node != null && node.isObject() ? node : null;
    }

    private JsonNode readTree(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            return null;
        }
    }
}
