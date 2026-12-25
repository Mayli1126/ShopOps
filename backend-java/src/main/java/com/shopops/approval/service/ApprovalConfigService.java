package com.shopops.approval.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.seed.catalog.SeedCatalog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Reads APPROVAL store config with per-key fallback to the bundled config-defaults snapshot.
 * Keys: approval_expiry_hours, approval_execution_max_retries,
 * approval_execution_backoff_seconds (D21 Q3/Q6).
 */
@Service
public class ApprovalConfigService {
    private static final String CONFIG_TYPE = "APPROVAL";
    private static final String KEY_EXPIRY = "approval_expiry_hours";
    private static final String KEY_MAX_RETRIES = "approval_execution_max_retries";
    private static final String KEY_BACKOFF = "approval_execution_backoff_seconds";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SeedCatalog seedCatalog;

    public ApprovalConfigService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                 SeedCatalog seedCatalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.seedCatalog = seedCatalog;
    }

    public ApprovalConfig load(String storeId) {
        JsonNode storeConfig = readStoreConfig(storeId).orElse(null);
        int expiry = intValue(storeConfig, KEY_EXPIRY, defaultInt(KEY_EXPIRY));
        if (expiry < 1 || expiry > 168) {
            expiry = defaultInt(KEY_EXPIRY);
        }
        int maxRetries = intValue(storeConfig, KEY_MAX_RETRIES, defaultInt(KEY_MAX_RETRIES));
        if (maxRetries < 0) {
            maxRetries = defaultInt(KEY_MAX_RETRIES);
        }
        List<Integer> backoff = backoffValue(storeConfig);
        if (backoff.isEmpty()) {
            backoff = defaultBackoff();
        }
        return new ApprovalConfig(expiry, maxRetries, List.copyOf(backoff));
    }

    private Optional<JsonNode> readStoreConfig(String storeId) {
        try {
            return jdbcTemplate.query(
                            "SELECT config_json FROM store_configs WHERE store_id = ? "
                                    + "AND config_type = ?",
                            (rs, rowNum) -> rs.getString("config_json"), storeId, CONFIG_TYPE)
                    .stream().findFirst().map(this::parseObject);
        } catch (RuntimeException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to load APPROVAL store config");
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

    private List<Integer> backoffValue(JsonNode node) {
        if (node == null || !node.has(KEY_BACKOFF)) {
            return List.of();
        }
        JsonNode array = node.get(KEY_BACKOFF);
        if (array == null || !array.isArray() || array.isEmpty()) {
            return List.of();
        }
        List<Integer> result = new ArrayList<>();
        for (JsonNode item : array) {
            if (!item.isIntegralNumber() || item.asInt() < 0) {
                return List.of();
            }
            result.add(item.asInt());
        }
        return result;
    }

    private int defaultInt(String key) {
        JsonNode node = seedCatalog.defaultsByKey().get(key);
        if (node == null || !node.isIntegralNumber()) {
            throw new IllegalStateException("Missing bundled config default: " + key);
        }
        return node.asInt();
    }

    private List<Integer> defaultBackoff() {
        JsonNode node = seedCatalog.defaultsByKey().get(KEY_BACKOFF);
        if (node == null || !node.isArray() || node.isEmpty()) {
            throw new IllegalStateException("Missing bundled config default: " + KEY_BACKOFF);
        }
        List<Integer> result = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isIntegralNumber() || item.asInt() < 0) {
                throw new IllegalStateException("Invalid bundled backoff default");
            }
            result.add(item.asInt());
        }
        return result;
    }

    public record ApprovalConfig(int expiryHours, int maxRetries, List<Integer> backoffSeconds) {
        public int backoffForAttempt(int failedAttempts) {
            if (backoffSeconds.isEmpty()) {
                return 0;
            }
            int index = Math.max(0, Math.min(failedAttempts - 1, backoffSeconds.size() - 1));
            return backoffSeconds.get(index);
        }
    }
}
