package com.shopops.anomaly.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.seed.catalog.SeedCatalog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** ANOMALY store config with SeedCatalog fallback. */
@Service
public class AnomalyConfigService {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SeedCatalog seedCatalog;

    public AnomalyConfigService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                SeedCatalog seedCatalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.seedCatalog = seedCatalog;
    }

    public AnomalyConfig load(String storeId) {
        ConfigRow row = jdbcTemplate.query(
                        "SELECT config_json, version FROM store_configs WHERE store_id = ? "
                                + "AND config_type = 'ANOMALY'",
                        (rs, rowNum) -> new ConfigRow(parse(rs.getString("config_json")),
                                rs.getLong("version")), storeId)
                .stream().findFirst().orElse(null);
        JsonNode root = row == null ? null : row.json();
        long version = row == null ? 0L : row.version();
        String thresholdVersion = row == null ? "default" : "store:" + row.version();
        return new AnomalyConfig(
                intVal(root, "late_shipment_hours", defInt("late_shipment_hours")),
                intVal(root, "logistics_stall_hours", defInt("logistics_stall_hours")),
                intVal(root, "refund_surge_window_hours", defInt("refund_surge_window_hours")),
                intVal(root, "refund_surge_min_paid_orders", defInt("refund_surge_min_paid_orders")),
                decimalVal(root, "refund_surge_rate", defDec("refund_surge_rate")),
                decimalVal(root, "refund_surge_ratio", defDec("refund_surge_ratio")),
                intVal(root, "refund_surge_baseline_days", defInt("refund_surge_baseline_days")),
                decimalVal(root, "refund_surge_baseline_min_rate",
                        defDec("refund_surge_baseline_min_rate")),
                longVal(root, "anomaly_high_amount_cents", defLong("anomaly_high_amount_cents")),
                longVal(root, "anomaly_high_order_count", defLong("anomaly_high_order_count")),
                intVal(root, "anomaly_high_duration_hours", defInt("anomaly_high_duration_hours")),
                longVal(root, "anomaly_medium_amount_cents", defLong("anomaly_medium_amount_cents")),
                longVal(root, "anomaly_medium_order_count", defLong("anomaly_medium_order_count")),
                intVal(root, "anomaly_medium_duration_hours",
                        defInt("anomaly_medium_duration_hours")),
                version, thresholdVersion);
    }

    private JsonNode parse(String json) {
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null && node.isObject() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private int intVal(JsonNode root, String key, int fallback) {
        if (root != null && root.has(key) && root.get(key).isNumber()
                && root.get(key).asInt() >= 0) {
            return root.get(key).asInt();
        }
        return fallback;
    }

    private long longVal(JsonNode root, String key, long fallback) {
        if (root != null && root.has(key) && root.get(key).isNumber()
                && root.get(key).asLong() >= 0) {
            return root.get(key).asLong();
        }
        return fallback;
    }

    private java.math.BigDecimal decimalVal(JsonNode root, String key,
                                            java.math.BigDecimal fallback) {
        if (root != null && root.has(key) && root.get(key).isNumber()
                && root.get(key).decimalValue().signum() >= 0) {
            return root.get(key).decimalValue();
        }
        return fallback;
    }

    private int defInt(String key) {
        JsonNode node = seedCatalog.defaultsByKey().get(key);
        if (node == null || !node.isNumber()) {
            throw new IllegalStateException("Missing config default: " + key);
        }
        return node.asInt();
    }

    private long defLong(String key) {
        JsonNode node = seedCatalog.defaultsByKey().get(key);
        if (node == null || !node.isNumber()) {
            throw new IllegalStateException("Missing config default: " + key);
        }
        return node.asLong();
    }

    private java.math.BigDecimal defDec(String key) {
        JsonNode node = seedCatalog.defaultsByKey().get(key);
        if (node == null || !node.isNumber()) {
            throw new IllegalStateException("Missing config default: " + key);
        }
        return node.decimalValue();
    }

    private record ConfigRow(JsonNode json, long version) {
    }

    public record AnomalyConfig(int lateShipmentHours, int logisticsStallHours,
                                int refundSurgeWindowHours, int refundSurgeMinPaidOrders,
                                java.math.BigDecimal refundSurgeRate,
                                java.math.BigDecimal refundSurgeRatio,
                                int refundSurgeBaselineDays,
                                java.math.BigDecimal refundSurgeBaselineMinRate,
                                long highAmountCents, long highOrderCount,
                                int highDurationHours, long mediumAmountCents,
                                long mediumOrderCount, int mediumDurationHours, long version,
                                String thresholdVersion) {
    }
}
