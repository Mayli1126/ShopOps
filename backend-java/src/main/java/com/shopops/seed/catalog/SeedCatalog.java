package com.shopops.seed.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Loads and validates T05 static seed catalog resources bundled under classpath:seed/.
 * All thresholds/defaults originate from seed/config-defaults.json (a byte-for-byte snapshot of
 * specs/config/config-defaults.json, guarded by a parity test).
 */
@Component
public class SeedCatalog {
    private static final String CATEGORIES_RESOURCE = "seed/catalog/categories.json";
    private static final String TEMPLATES_RESOURCE = "seed/catalog/product-templates.json";
    private static final String CONFIG_DEFAULTS_RESOURCE = "seed/config-defaults.json";

    private final List<CategoryDef> categories;
    private final List<CategoryDef> roots;
    private final List<CategoryDef> leaves;
    private final Map<String, List<TemplateDef>> templatesByCategory;
    private final Map<String, String> configJsonByType;
    private final Map<String, JsonNode> defaultsByKey;
    private final int titleMaxChars;
    private final InventoryDefaults inventoryDefaults;

    public SeedCatalog(ObjectMapper objectMapper) {
        try {
            this.categories = loadCategories(objectMapper);
            Map<String, CategoryDef> byKey = new LinkedHashMap<>();
            for (CategoryDef def : categories) {
                byKey.put(def.key(), def);
            }
            this.roots = categories.stream().filter(c -> c.parentKey() == null).toList();
            this.leaves = categories.stream().filter(c -> c.parentKey() != null).toList();

            ConfigData configData = loadConfigDefaults(objectMapper);
            this.configJsonByType = configData.jsonByType();
            this.defaultsByKey = configData.defaultsByKey();
            this.titleMaxChars = requireInt("product_title_max_chars");
            this.inventoryDefaults = new InventoryDefaults(
                    requireInt("inventory_safety_stock"),
                    requireInt("inventory_lead_time_days"),
                    requireInt("inventory_safety_cover_days"),
                    requireInt("inventory_near_stockout_days"),
                    requireInt("inventory_slow_moving_days"),
                    requireInt("inventory_slow_moving_min_available"));
            this.templatesByCategory = loadTemplates(objectMapper, byKey, leaves);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load seed catalog resources", ex);
        }
    }

    private static List<CategoryDef> loadCategories(ObjectMapper objectMapper) throws IOException {
        JsonNode root = readResource(objectMapper, CATEGORIES_RESOURCE);
        JsonNode nodes = root.path("categories");
        if (!nodes.isArray() || nodes.isEmpty()) {
            throw new IllegalStateException("categories.json has no categories");
        }
        List<CategoryDef> result = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (JsonNode node : nodes) {
            String key = text(node, "key");
            String name = text(node, "name");
            JsonNode parentNode = node.get("parent_key");
            String parentKey = parentNode == null || parentNode.isNull() ? null : parentNode.asText();
            int sortNo = node.path("sort_no").asInt();
            if (!keys.add(key)) {
                throw new IllegalStateException("Duplicate category key: " + key);
            }
            if (name.isBlank()) {
                throw new IllegalStateException("Blank category name for " + key);
            }
            result.add(new CategoryDef(key, name, parentKey, sortNo));
        }
        Map<String, CategoryDef> byKey = new LinkedHashMap<>();
        for (CategoryDef def : result) {
            byKey.put(def.key(), def);
        }
        for (CategoryDef def : result) {
            if (def.parentKey() != null) {
                CategoryDef parent = byKey.get(def.parentKey());
                if (parent == null) {
                    throw new IllegalStateException("Unknown parent category: " + def.parentKey());
                }
                if (parent.parentKey() != null) {
                    throw new IllegalStateException("Category hierarchy deeper than two levels: " + def.key());
                }
            }
        }
        for (CategoryDef def : result) {
            Set<String> seen = new HashSet<>();
            CategoryDef cursor = def;
            while (cursor != null) {
                if (!seen.add(cursor.key())) {
                    throw new IllegalStateException("Category cycle detected at " + def.key());
                }
                cursor = cursor.parentKey() == null ? null : byKey.get(cursor.parentKey());
            }
        }
        for (CategoryDef leaf : result) {
            if (leaf.parentKey() != null) {
                String resourcePath = "static/seed/placeholders/" + leaf.key().toLowerCase() + ".svg";
                if (!new ClassPathResource(resourcePath).exists()) {
                    throw new IllegalStateException("Missing placeholder image resource: " + resourcePath);
                }
            }
        }
        return List.copyOf(result);
    }

    private static ConfigData loadConfigDefaults(ObjectMapper objectMapper) throws IOException {
        JsonNode root = readResource(objectMapper, CONFIG_DEFAULTS_RESOURCE);
        JsonNode keys = root.path("keys");
        if (!keys.isArray() || keys.isEmpty()) {
            throw new IllegalStateException("config-defaults.json has no keys");
        }
        Map<String, JsonNode> defaultsByKey = new LinkedHashMap<>();
        Map<String, ObjectNode> grouped = new LinkedHashMap<>();
        for (JsonNode item : keys) {
            String key = text(item, "key");
            String configType = text(item, "config_type");
            JsonNode defaultNode = item.get("default");
            if (defaultNode == null) {
                throw new IllegalStateException("Missing default for config key " + key);
            }
            if (defaultsByKey.put(key, defaultNode) != null) {
                throw new IllegalStateException("Duplicate config key " + key);
            }
            ObjectNode group = grouped.computeIfAbsent(configType, ignored -> objectMapper.createObjectNode());
            group.set(key, defaultNode.deepCopy());
        }
        Map<String, String> jsonByType = new LinkedHashMap<>();
        for (Map.Entry<String, ObjectNode> entry : grouped.entrySet()) {
            jsonByType.put(entry.getKey(), objectMapper.writeValueAsString(entry.getValue()));
        }
        return new ConfigData(defaultsByKey, jsonByType);
    }

    private Map<String, List<TemplateDef>> loadTemplates(ObjectMapper objectMapper,
                                                         Map<String, CategoryDef> categoryByKey,
                                                         List<CategoryDef> leafCategories) throws IOException {
        JsonNode root = readResource(objectMapper, TEMPLATES_RESOURCE);
        JsonNode nodes = root.path("templates");
        if (!nodes.isArray() || nodes.isEmpty()) {
            throw new IllegalStateException("product-templates.json has no templates");
        }
        int maxTitleChars = defaultsByKey.get("product_title_max_chars").asInt();
        Map<String, List<TemplateDef>> grouped = new LinkedHashMap<>();
        for (CategoryDef leaf : leafCategories) {
            grouped.put(leaf.key(), new ArrayList<>());
        }
        Set<String> keys = new HashSet<>();
        for (JsonNode node : nodes) {
            String templateKey = text(node, "template_key");
            if (!keys.add(templateKey)) {
                throw new IllegalStateException("Duplicate template key: " + templateKey);
            }
            String source = text(node, "source");
            if (!Set.of("DUMMYJSON_PATTERN", "SYNTHETIC").contains(source)) {
                throw new IllegalStateException("Unsupported template source: " + source);
            }
            String categoryKey = text(node, "category_key");
            CategoryDef category = categoryByKey.get(categoryKey);
            if (category == null || category.parentKey() == null) {
                throw new IllegalStateException("Template must target a leaf category: " + categoryKey);
            }
            String titleBase = text(node, "title_base");
            if (titleBase.codePointCount(0, titleBase.length()) > maxTitleChars) {
                throw new IllegalStateException("Template title exceeds title limit: " + templateKey);
            }
            long priceMin = node.path("price_min_cents").asLong(-1);
            long priceMax = node.path("price_max_cents").asLong(-1);
            if (priceMin <= 0 || priceMax < priceMin) {
                throw new IllegalStateException("Invalid price band for " + templateKey);
            }
            ObjectNode specsNode = (ObjectNode) node.get("spec_options");
            if (specsNode == null || specsNode.isEmpty()) {
                throw new IllegalStateException("Missing spec_options for " + templateKey);
            }
            LinkedHashMap<String, List<String>> specOptions = new LinkedHashMap<>();
            long combinations = 1;
            var fields = specsNode.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                List<String> values = new ArrayList<>();
                for (JsonNode value : entry.getValue()) {
                    values.add(value.asText());
                }
                if (values.isEmpty()) {
                    throw new IllegalStateException("Empty spec option for " + templateKey);
                }
                specOptions.put(entry.getKey(), List.copyOf(values));
                combinations *= values.size();
            }
            if (combinations < 5) {
                throw new IllegalStateException("Template needs at least 5 spec combinations: " + templateKey);
            }
            List<String> sellingPoints = new ArrayList<>();
            for (JsonNode point : node.path("selling_points")) {
                sellingPoints.add(point.asText());
            }
            if (sellingPoints.isEmpty()) {
                throw new IllegalStateException("Template missing selling points: " + templateKey);
            }
            TemplateDef def = new TemplateDef(
                    templateKey,
                    source,
                    categoryKey,
                    titleBase,
                    text(node, "brand"),
                    text(node, "description"),
                    List.copyOf(sellingPoints),
                    priceMin,
                    priceMax,
                    Collections.unmodifiableMap(specOptions),
                    combinations);
            grouped.get(categoryKey).add(def);
        }
        for (CategoryDef leaf : leafCategories) {
            if (grouped.get(leaf.key()).isEmpty()) {
                throw new IllegalStateException("No templates for leaf category " + leaf.key());
            }
        }
        Map<String, List<TemplateDef>> immutable = new LinkedHashMap<>();
        grouped.forEach((key, value) -> immutable.put(key, List.copyOf(value)));
        return Collections.unmodifiableMap(immutable);
    }

    private static JsonNode readResource(ObjectMapper objectMapper, String resource) throws IOException {
        ClassPathResource path = new ClassPathResource(resource);
        if (!path.exists()) {
            throw new IllegalStateException("Missing seed resource: " + resource);
        }
        try (InputStream in = path.getInputStream()) {
            return objectMapper.readTree(in);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || value.asText().isBlank()) {
            throw new IllegalStateException("Missing required field '" + field + "'");
        }
        return value.asText();
    }

    private int requireInt(String key) {
        JsonNode node = defaultsByKey.get(key);
        if (node == null || !node.isIntegralNumber()) {
            throw new IllegalStateException("Missing integer config default: " + key);
        }
        return node.asInt();
    }

    public List<CategoryDef> categories() { return categories; }
    public List<CategoryDef> roots() { return roots; }
    public List<CategoryDef> leaves() { return leaves; }
    public Map<String, List<TemplateDef>> templatesByCategory() { return templatesByCategory; }
    public Map<String, String> configJsonByType() { return configJsonByType; }
    public Map<String, JsonNode> defaultsByKey() { return defaultsByKey; }
    public int titleMaxChars() { return titleMaxChars; }
    public InventoryDefaults inventoryDefaults() { return inventoryDefaults; }

    public record CategoryDef(String key, String name, String parentKey, int sortNo) {
    }

    public record TemplateDef(
            String templateKey,
            String source,
            String categoryKey,
            String titleBase,
            String brand,
            String description,
            List<String> sellingPoints,
            long priceMinCents,
            long priceMaxCents,
            Map<String, List<String>> specOptions,
            long specCombinationCount) {
    }

    public record InventoryDefaults(
            int safetyStock,
            int leadTimeDays,
            int safetyCoverDays,
            int nearStockoutDays,
            int slowMovingDays,
            int slowMovingMinAvailable) {
    }

    private record ConfigData(Map<String, JsonNode> defaultsByKey, Map<String, String> jsonByType) {
    }
}
