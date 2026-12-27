package com.shopops.internal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.seed.catalog.SeedCatalog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Reads AGENT store config delegation_ttl_hours with bundled default fallback. */
@Service
public class DelegationConfigService {
    private static final String KEY = "delegation_ttl_hours";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SeedCatalog seedCatalog;

    public DelegationConfigService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                   SeedCatalog seedCatalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.seedCatalog = seedCatalog;
    }

    public int ttlHours(String storeId) {
        int fallback = defaultHours();
        String json = jdbcTemplate.query(
                        "SELECT config_json FROM store_configs WHERE store_id = ? "
                                + "AND config_type = 'AGENT'",
                        (rs, rowNum) -> rs.getString("config_json"), storeId)
                .stream().findFirst().orElse(null);
        if (json == null || json.isBlank()) {
            return fallback;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (node != null && node.path(KEY).isIntegralNumber()) {
                int value = node.path(KEY).asInt();
                if (value >= 1) {
                    return Math.min(value, 720);
                }
            }
        } catch (Exception ignored) {
            // fall back to bundled default
        }
        return fallback;
    }

    private int defaultHours() {
        JsonNode node = seedCatalog.defaultsByKey().get(KEY);
        if (node == null || !node.isIntegralNumber() || node.asInt() < 1) {
            return 48;
        }
        return node.asInt();
    }
}
