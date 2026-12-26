package com.shopops.inventory.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.seed.catalog.SeedCatalog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Optional;

/** Reads INVENTORY store config with SeedCatalog fallback (D25/T14). */
@Service
public class InventoryConfigService {
    private static final String KEY_SAFETY_STOCK = "inventory_safety_stock";
    private static final String KEY_LEAD_TIME = "inventory_lead_time_days";
    private static final String KEY_SAFETY_COVER = "inventory_safety_cover_days";
    private static final String KEY_NEAR_STOCKOUT = "inventory_near_stockout_days";
    private static final String KEY_SLOW_MOVING = "inventory_slow_moving_days";
    private static final String KEY_SLOW_MOVING_MIN = "inventory_slow_moving_min_available";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SeedCatalog seedCatalog;

    public InventoryConfigService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                  SeedCatalog seedCatalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.seedCatalog = seedCatalog;
    }

    public Defaults load(String storeId) {
        JsonNode root = readStoreConfig(storeId).orElse(null);
        return new Defaults(
                nonNegative(root, KEY_SAFETY_STOCK),
                nonNegative(root, KEY_LEAD_TIME),
                nonNegative(root, KEY_SAFETY_COVER),
                nonNegative(root, KEY_NEAR_STOCKOUT),
                nonNegative(root, KEY_SLOW_MOVING),
                nonNegative(root, KEY_SLOW_MOVING_MIN));
    }

    private int nonNegative(JsonNode root, String key) {
        int fallback = defaultInt(key);
        if (root != null && root.has(key) && root.get(key).isIntegralNumber()) {
            int value = root.get(key).asInt();
            if (value >= 0) {
                return value;
            }
        }
        return fallback;
    }

    private Optional<JsonNode> readStoreConfig(String storeId) {
        try {
            return jdbcTemplate.query(
                            "SELECT config_json FROM store_configs WHERE store_id = ? "
                                    + "AND config_type = 'INVENTORY'",
                            (rs, rowNum) -> rs.getString("config_json"), storeId)
                    .stream().findFirst().map(this::parseObject);
        } catch (RuntimeException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to load INVENTORY store config");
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

    private int defaultInt(String key) {
        JsonNode node = seedCatalog.defaultsByKey().get(key);
        if (node == null || !node.isIntegralNumber()) {
            throw new IllegalStateException("Missing bundled config default: " + key);
        }
        return node.asInt();
    }

    public record Defaults(int safetyStock, int leadTimeDays, int safetyCoverDays,
                           int nearStockoutDays, int slowMovingDays,
                           int slowMovingMinAvailable) {
    }
}
