package com.shopops.logistics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.seed.catalog.SeedCatalog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * Reads logistics thresholds with fallback to bundled SeedCatalog defaults:
 * order_auto_complete_days (ORDER), logistics_stall_hours / anomaly_high_duration_hours /
 * anomaly_medium_duration_hours (ANOMALY). Callback window reuses payment_callback_window_minutes
 * via PaymentConfigService per D23.
 */
@Service
public class LogisticsConfigService {
    private static final String KEY_AUTO_COMPLETE = "order_auto_complete_days";
    private static final String KEY_STALL = "logistics_stall_hours";
    private static final String KEY_HIGH_DURATION = "anomaly_high_duration_hours";
    private static final String KEY_MEDIUM_DURATION = "anomaly_medium_duration_hours";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SeedCatalog seedCatalog;

    public LogisticsConfigService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                  SeedCatalog seedCatalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.seedCatalog = seedCatalog;
    }

    public int autoCompleteDays(String storeId) {
        JsonNode config = readStoreConfig(storeId, "ORDER").orElse(null);
        int days = intValue(config, KEY_AUTO_COMPLETE, defaultInt(KEY_AUTO_COMPLETE));
        if (days < 0) {
            days = defaultInt(KEY_AUTO_COMPLETE);
        }
        return days;
    }

    public StallConfig stallConfig(String storeId) {
        JsonNode config = readStoreConfig(storeId, "ANOMALY").orElse(null);
        int stallHours = intValue(config, KEY_STALL, defaultInt(KEY_STALL));
        if (stallHours < 1) {
            stallHours = defaultInt(KEY_STALL);
        }
        int highHours = intValue(config, KEY_HIGH_DURATION, defaultInt(KEY_HIGH_DURATION));
        if (highHours < 0) {
            highHours = defaultInt(KEY_HIGH_DURATION);
        }
        int mediumHours = intValue(config, KEY_MEDIUM_DURATION, defaultInt(KEY_MEDIUM_DURATION));
        if (mediumHours < 0) {
            mediumHours = defaultInt(KEY_MEDIUM_DURATION);
        }
        return new StallConfig(stallHours, highHours, mediumHours);
    }

    private Optional<JsonNode> readStoreConfig(String storeId, String configType) {
        try {
            return jdbcTemplate.query(
                            "SELECT config_json FROM store_configs WHERE store_id = ? AND config_type = ?",
                            (rs, rowNum) -> rs.getString("config_json"), storeId, configType)
                    .stream().findFirst().map(this::parseObject);
        } catch (RuntimeException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to load " + configType + " store config");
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

    public record StallConfig(int stallHours, int highDurationHours, int mediumDurationHours) {
    }
}
