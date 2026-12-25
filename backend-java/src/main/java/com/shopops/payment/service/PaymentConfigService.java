package com.shopops.payment.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.seed.catalog.SeedCatalog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * Reads payment thresholds from store_configs(ORDER) with per-key fallback to the bundled
 * SeedCatalog config-defaults snapshot: payment_callback_window_minutes and
 * payment_pending_stuck_hours (D22).
 */
@Service
public class PaymentConfigService {
    private static final String KEY_WINDOW = "payment_callback_window_minutes";
    private static final String KEY_STUCK_HOURS = "payment_pending_stuck_hours";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SeedCatalog seedCatalog;

    public PaymentConfigService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                SeedCatalog seedCatalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.seedCatalog = seedCatalog;
    }

    public PaymentConfig load(String storeId) {
        JsonNode store = readStoreConfig(storeId).orElse(null);
        int window = intValue(store, KEY_WINDOW, defaultInt(KEY_WINDOW));
        if (window < 1) {
            window = defaultInt(KEY_WINDOW);
        }
        int stuck = intValue(store, KEY_STUCK_HOURS, defaultInt(KEY_STUCK_HOURS));
        if (stuck < 1) {
            stuck = defaultInt(KEY_STUCK_HOURS);
        }
        return new PaymentConfig(window, stuck);
    }

    private Optional<JsonNode> readStoreConfig(String storeId) {
        try {
            return jdbcTemplate.query(
                            "SELECT config_json FROM store_configs WHERE store_id = ? "
                                    + "AND config_type = 'ORDER'",
                            (rs, rowNum) -> rs.getString("config_json"), storeId)
                    .stream().findFirst().map(this::parseObject);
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

    public record PaymentConfig(int callbackWindowMinutes, int pendingStuckHours) {
    }
}
