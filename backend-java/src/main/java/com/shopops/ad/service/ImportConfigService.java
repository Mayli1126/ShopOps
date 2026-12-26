package com.shopops.ad.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.seed.catalog.SeedCatalog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** IMPORT store config (max upload bytes/rows) with SeedCatalog fallback. */
@Service
public class ImportConfigService {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SeedCatalog seedCatalog;

    public ImportConfigService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                               SeedCatalog seedCatalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.seedCatalog = seedCatalog;
    }

    public ImportConfig load(String storeId) {
        JsonNode root = jdbcTemplate.query(
                        "SELECT config_json FROM store_configs WHERE store_id = ? "
                                + "AND config_type = 'IMPORT'",
                        (rs, rowNum) -> parse(rs.getString("config_json")), storeId)
                .stream().findFirst().orElse(null);
        return new ImportConfig(
                longValue(root, "import_max_bytes", defaultLong("import_max_bytes")),
                intValue(root, "import_max_rows", defaultInt("import_max_rows")));
    }

    private JsonNode parse(String json) {
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null && node.isObject() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private long longValue(JsonNode root, String key, long fallback) {
        if (root != null && root.has(key) && root.get(key).isNumber()
                && root.get(key).asLong() > 0) {
            return root.get(key).asLong();
        }
        return fallback;
    }

    private int intValue(JsonNode root, String key, int fallback) {
        if (root != null && root.has(key) && root.get(key).isNumber()
                && root.get(key).asInt() > 0) {
            return root.get(key).asInt();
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

    public record ImportConfig(long maxBytes, int maxRows) {
    }
}
