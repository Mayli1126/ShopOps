package com.shopops.order.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.seed.catalog.SeedCatalog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * Reads ORDER store config (payment_timeout_minutes, freight_flat_cents,
 * free_shipping_threshold_cents) from store_configs and falls back to the bundled T05
 * config-defaults snapshot (never hardcoded). REAL stores created via T06 have no config rows.
 */
@Service
public class OrderConfigService {
    private static final String KEY_TIMEOUT = "payment_timeout_minutes";
    private static final String KEY_FREIGHT = "freight_flat_cents";
    private static final String KEY_THRESHOLD = "free_shipping_threshold_cents";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SeedCatalog seedCatalog;

    public OrderConfigService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                              SeedCatalog seedCatalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.seedCatalog = seedCatalog;
    }

    public OrderConfig load(String storeId) {
        JsonNode configNode = readStoreOrderConfig(storeId).orElse(null);
        int timeout = intValue(configNode, KEY_TIMEOUT, defaultInt(KEY_TIMEOUT));
        int freight = intValue(configNode, KEY_FREIGHT, defaultInt(KEY_FREIGHT));
        int threshold = intValue(configNode, KEY_THRESHOLD, defaultInt(KEY_THRESHOLD));
        if (timeout < 1) {
            timeout = defaultInt(KEY_TIMEOUT);
        }
        if (freight < 0) {
            freight = defaultInt(KEY_FREIGHT);
        }
        if (threshold < 0) {
            threshold = defaultInt(KEY_THRESHOLD);
        }
        return new OrderConfig(timeout, freight, threshold);
    }

    private Optional<JsonNode> readStoreOrderConfig(String storeId) {
        try {
            return jdbcTemplate.query(
                            "SELECT config_json FROM store_configs WHERE store_id = ? AND config_type = 'ORDER'",
                            (rs, rowNum) -> rs.getString("config_json"), storeId)
                    .stream().findFirst()
                    .map(this::parseObject);
        } catch (RuntimeException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to load ORDER store config");
        }
    }

    private JsonNode parseObject(String json) {
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null && node.isObject() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private static int intValue(JsonNode node, String key, int fallback) {
        if (node != null && node.has(key) && node.get(key).isIntegralNumber()) {
            return node.get(key).asInt();
        }
        return fallback;
    }

    private int defaultInt(String key) {
        JsonNode node = seedCatalog.defaultsByKey().get(key);
        if (node == null || !node.isIntegralNumber()) {
            throw new IllegalStateException("Missing bundled config default: " + key);
        }
        return node.asInt();
    }

    public record OrderConfig(int paymentTimeoutMinutes, int freightFlatCents,
                              int freeShippingThresholdCents) {
    }
}
