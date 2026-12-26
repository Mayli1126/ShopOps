package com.shopops.ad.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.seed.catalog.SeedCatalog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Optional;

/** AD config (store_configs type AD) with SeedCatalog fallback. */
@Service
public class AdConfigService {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SeedCatalog seedCatalog;

    public AdConfigService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                           SeedCatalog seedCatalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.seedCatalog = seedCatalog;
    }

    public AdConfig load(String storeId) {
        ConfigRow row = readConfig(storeId);
        JsonNode root = row == null ? null : row.json();
        long version = row == null ? 0L : row.version();
        String thresholdVersion = row == null ? "default" : "store:" + row.version();
        return new AdConfig(
                longValue(root, "ad_no_conversion_spend_cents", defaultLong("ad_no_conversion_spend_cents")),
                intValue(root, "ad_no_conversion_days", defaultInt("ad_no_conversion_days")),
                decimalValue(root, "ad_default_target_roas", defaultDecimal("ad_default_target_roas")),
                decimalValue(root, "ad_ctr_drop_ratio", defaultDecimal("ad_ctr_drop_ratio")),
                intValue(root, "ad_ctr_baseline_days", defaultInt("ad_ctr_baseline_days")),
                longValue(root, "ad_ctr_min_impressions", defaultLong("ad_ctr_min_impressions")),
                decimalValue(root, "ad_cpc_spike_ratio", defaultDecimal("ad_cpc_spike_ratio")),
                intValue(root, "ad_cpc_baseline_days", defaultInt("ad_cpc_baseline_days")),
                longValue(root, "ad_cpc_min_clicks", defaultLong("ad_cpc_min_clicks")),
                intValue(root, "ad_low_roas_days", defaultInt("ad_low_roas_days")),
                version, thresholdVersion);
    }

    private ConfigRow readConfig(String storeId) {
        return jdbcTemplate.query(
                        "SELECT config_json, version FROM store_configs WHERE store_id = ? "
                                + "AND config_type = 'AD'",
                        (rs, rowNum) -> new ConfigRow(parse(rs.getString("config_json")),
                                rs.getLong("version")), storeId)
                .stream().findFirst().orElse(null);
    }

    private JsonNode parse(String json) {
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null && node.isObject() ? node : null;
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to parse AD store config");
        }
    }

    private int intValue(JsonNode root, String key, int fallback) {
        if (root != null && root.has(key) && root.get(key).isNumber()) {
            int value = root.get(key).asInt();
            if (value >= 0) {
                return value;
            }
        }
        return fallback;
    }

    private long longValue(JsonNode root, String key, long fallback) {
        if (root != null && root.has(key) && root.get(key).isNumber()) {
            long value = root.get(key).asLong();
            if (value >= 0) {
                return value;
            }
        }
        return fallback;
    }

    private BigDecimal decimalValue(JsonNode root, String key, BigDecimal fallback) {
        if (root != null && root.has(key) && root.get(key).isNumber()) {
            BigDecimal value = root.get(key).decimalValue();
            if (value.signum() >= 0) {
                return value;
            }
        }
        return fallback;
    }

    private int defaultInt(String key) {
        JsonNode node = seedCatalog.defaultsByKey().get(key);
        if (node == null || !node.isNumber()) {
            throw new IllegalStateException("Missing config default: " + key);
        }
        return node.asInt();
    }

    private long defaultLong(String key) {
        JsonNode node = seedCatalog.defaultsByKey().get(key);
        if (node == null || !node.isNumber()) {
            throw new IllegalStateException("Missing config default: " + key);
        }
        return node.asLong();
    }

    private BigDecimal defaultDecimal(String key) {
        JsonNode node = seedCatalog.defaultsByKey().get(key);
        if (node == null || !node.isNumber()) {
            throw new IllegalStateException("Missing config default: " + key);
        }
        return node.decimalValue();
    }

    private record ConfigRow(JsonNode json, long version) {
    }

    public record AdConfig(long noConversionSpendCents, int noConversionDays,
                           BigDecimal defaultTargetRoas, BigDecimal ctrDropRatio,
                           int ctrBaselineDays, long ctrMinImpressions,
                           BigDecimal cpcSpikeRatio, int cpcBaselineDays,
                           long cpcMinClicks, int lowRoasDays, long version,
                           String thresholdVersion) {
    }
}
