package com.shopops.catalog.service;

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

/** Reads PRODUCT_COMPLIANCE store config with SeedCatalog fallback (D25). */
@Service
public class ProductComplianceConfigService {
    private static final String KEY_TITLE_MAX = "product_title_max_chars";
    private static final String KEY_MAX_RATIO = "product_price_anomaly_max_ratio";
    private static final String KEY_MIN_RATIO = "product_price_anomaly_min_ratio";
    private static final List<String> DEFAULT_BANNED_WORDS = List.of(
            "违禁", "假货", "仿冒", "盗版", "毒品", "枪支");
    private static final List<String> DEFAULT_PROTECTED_BRANDS = List.of(
            "Nike", "Adidas", "Apple", "Huawei", "Xiaomi", "Gucci", "Chanel", "Rolex", "Dior",
            "Puma", "Samsung", "Sony", "耐克", "阿迪达斯", "华为", "小米");

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SeedCatalog seedCatalog;

    public ProductComplianceConfigService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                          SeedCatalog seedCatalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.seedCatalog = seedCatalog;
    }

    public ProductComplianceConfig load(String storeId) {
        JsonNode root = readStoreConfig(storeId).orElse(null);
        int titleMax = intValue(root, KEY_TITLE_MAX, defaultInt(KEY_TITLE_MAX));
        if (titleMax < 1) {
            titleMax = defaultInt(KEY_TITLE_MAX);
        }
        double maxRatio = doubleValue(root, KEY_MAX_RATIO,
                defaultDouble(KEY_MAX_RATIO));
        if (maxRatio <= 0) {
            maxRatio = defaultDouble(KEY_MAX_RATIO);
        }
        double minRatio = doubleValue(root, KEY_MIN_RATIO,
                defaultDouble(KEY_MIN_RATIO));
        if (minRatio < 0) {
            minRatio = defaultDouble(KEY_MIN_RATIO);
        }
        List<String> banned = stringList(root, List.of("banned_words", "banned_keywords",
                "forbidden_words"), DEFAULT_BANNED_WORDS);
        List<String> brands = stringList(root, List.of("protected_brands", "brand_words"),
                DEFAULT_PROTECTED_BRANDS);
        return new ProductComplianceConfig(titleMax, maxRatio, minRatio, banned, brands);
    }

    private Optional<JsonNode> readStoreConfig(String storeId) {
        try {
            return jdbcTemplate.query(
                            "SELECT config_json FROM store_configs WHERE store_id = ? "
                                    + "AND config_type = 'PRODUCT_COMPLIANCE'",
                            (rs, rowNum) -> rs.getString("config_json"), storeId)
                    .stream().findFirst().map(this::parseObject);
        } catch (RuntimeException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR,
                    "Failed to load PRODUCT_COMPLIANCE store config");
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

    private static double doubleValue(JsonNode node, String key, double fallback) {
        if (node != null && node.has(key) && node.get(key).isNumber()) {
            return node.get(key).asDouble();
        }
        return fallback;
    }

    private List<String> stringList(JsonNode node, List<String> keys, List<String> defaults) {
        if (node != null) {
            for (String key : keys) {
                JsonNode value = node.get(key);
                if (value != null && value.isArray()) {
                    List<String> result = new ArrayList<>();
                    for (JsonNode item : value) {
                        if (item.isTextual() && !item.asText().isBlank()) {
                            result.add(item.asText());
                        }
                    }
                    if (!result.isEmpty()) {
                        return List.copyOf(result);
                    }
                }
            }
        }
        return defaults;
    }

    private int defaultInt(String key) {
        JsonNode node = seedCatalog.defaultsByKey().get(key);
        if (node == null || !node.isIntegralNumber()) {
            throw new IllegalStateException("Missing bundled config default: " + key);
        }
        return node.asInt();
    }

    private double defaultDouble(String key) {
        JsonNode node = seedCatalog.defaultsByKey().get(key);
        if (node == null || !node.isNumber()) {
            throw new IllegalStateException("Missing bundled config default: " + key);
        }
        return node.asDouble();
    }

    public record ProductComplianceConfig(int titleMaxChars, double maxPriceCostRatio,
                                          double minPriceCostRatio, List<String> bannedWords,
                                          List<String> protectedBrands) {
    }
}
