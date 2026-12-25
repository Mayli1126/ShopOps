package com.shopops.aftersales.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.seed.catalog.SeedCatalog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * Reads refund/after-sales thresholds from store_configs(REFUND) with SeedCatalog fallback:
 * return_window_days and compensation_max_cents (D24).
 */
@Service
public class RefundConfigService {
    private static final String KEY_WINDOW = "return_window_days";
    private static final String KEY_COMPENSATION_MAX = "compensation_max_cents";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SeedCatalog seedCatalog;

    public RefundConfigService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                               SeedCatalog seedCatalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.seedCatalog = seedCatalog;
    }

    public RefundConfig load(String storeId) {
        JsonNode store = readStoreConfig(storeId).orElse(null);
        int window = intValue(store, KEY_WINDOW, defaultInt(KEY_WINDOW));
        if (window < 0) {
            window = defaultInt(KEY_WINDOW);
        }
        long compensationMax = longValue(store, KEY_COMPENSATION_MAX,
                defaultLong(KEY_COMPENSATION_MAX));
        if (compensationMax < 0) {
            compensationMax = defaultLong(KEY_COMPENSATION_MAX);
        }
        return new RefundConfig(window, compensationMax);
    }

    public int returnWindowDays(String storeId) {
        return load(storeId).returnWindowDays();
    }

    public long compensationMaxCents(String storeId) {
        return load(storeId).compensationMaxCents();
    }

    private Optional<JsonNode> readStoreConfig(String storeId) {
        try {
            return jdbcTemplate.query(
                            "SELECT config_json FROM store_configs WHERE store_id = ? "
                                    + "AND config_type = 'REFUND'",
                            (rs, rowNum) -> rs.getString("config_json"), storeId)
                    .stream().findFirst().map(this::parseObject);
        } catch (RuntimeException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to load REFUND store config");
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

    private static long longValue(JsonNode node, String key, long fallback) {
        if (node != null && node.has(key) && node.get(key).isIntegralNumber()) {
            return node.get(key).asLong();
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

    private long defaultLong(String key) {
        JsonNode node = seedCatalog.defaultsByKey().get(key);
        if (node == null || !node.isIntegralNumber()) {
            throw new IllegalStateException("Missing bundled config default: " + key);
        }
        return node.asLong();
    }

    public record RefundConfig(int returnWindowDays, long compensationMaxCents) {
    }
}
