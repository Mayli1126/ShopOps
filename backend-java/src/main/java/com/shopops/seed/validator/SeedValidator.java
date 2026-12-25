package com.shopops.seed.validator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.seed.SeedPlan;
import com.shopops.seed.SeedRequest;
import com.shopops.seed.catalog.SeedCatalog;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Deterministic post-seed validation against actual database rows and static resources.
 */
@Component
public class SeedValidator {
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");
    private static final Pattern ID_CARD = Pattern.compile("(?<!\\d)\\d{17}[0-9Xx](?!\\d)");
    private static final Pattern EXTERNAL_URL = Pattern.compile("https?://", Pattern.CASE_INSENSITIVE);

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SeedCatalog catalog;

    public SeedValidator(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, SeedCatalog catalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.catalog = catalog;
    }

    public List<String> validate(SeedPlan plan, SeedRequest request) {
        List<String> errors = new ArrayList<>();
        validateStores(plan, request, errors);
        validateUsersAndMembers(plan, errors);
        validateCategories(plan, errors);
        validateProductsAndSkus(plan, errors);
        validateInventory(plan, errors);
        validatePolicies(plan, errors);
        validateStoreConfigs(plan, errors);
        validatePii(errors);
        return errors;
    }

    private void validateStores(SeedPlan plan, SeedRequest request, List<String> errors) {
        List<Map<String, Object>> stores = jdbcTemplate.queryForList(
                "SELECT id, name, owner_id, status, timezone, seed_version FROM stores "
                        + "WHERE store_type = 'DEMO' AND deleted_at IS NULL");
        if (stores.size() != request.storeCount()) {
            errors.add("DEMO store count expected " + request.storeCount() + " but was " + stores.size());
        }
        Set<String> expectedNames = new HashSet<>();
        for (SeedPlan.SeedStore store : plan.stores()) {
            expectedNames.add(store.name());
        }
        Set<String> actualNames = new HashSet<>();
        for (Map<String, Object> store : stores) {
            String name = String.valueOf(store.get("name"));
            actualNames.add(name);
            if (!"ACTIVE".equals(store.get("status"))) {
                errors.add("Store is not ACTIVE: " + name);
            }
            if (!"Asia/Shanghai".equals(store.get("timezone"))) {
                errors.add("Store timezone mismatch: " + name);
            }
            if (!request.seedVersion().equals(store.get("seed_version"))) {
                errors.add("Store seed_version mismatch: " + name);
            }
        }
        if (!expectedNames.equals(actualNames)) {
            errors.add("DEMO store names do not match expected seed stores");
        }
    }

    private void validateUsersAndMembers(SeedPlan plan, List<String> errors) {
        Integer platformAdmins = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM users WHERE platform_role = 'PLATFORM_ADMIN' AND deleted_at IS NULL",
                Integer.class);
        if (platformAdmins == null || platformAdmins != 1) {
            errors.add("Expected exactly 1 platform admin but was " + platformAdmins);
        }

        Map<String, SeedPlan.SeedUser> expectedUsers = new LinkedHashMap<>();
        for (SeedPlan.SeedUser user : plan.users()) {
            expectedUsers.put(user.username(), user);
        }
        List<Map<String, Object>> users = jdbcTemplate.queryForList(
                "SELECT id, username, nickname, platform_role, status, deleted_at FROM users");
        Map<String, Map<String, Object>> actualByUsername = new HashMap<>();
        for (Map<String, Object> user : users) {
            actualByUsername.put(String.valueOf(user.get("username")), user);
        }
        for (SeedPlan.SeedUser expected : plan.users()) {
            Map<String, Object> actual = actualByUsername.get(expected.username());
            if (actual == null) {
                errors.add("Missing seed user: " + expected.username());
                continue;
            }
            if (actual.get("deleted_at") != null) {
                errors.add("Seed user is soft-deleted: " + expected.username());
            }
            if (!expected.platformRole().equals(actual.get("platform_role"))) {
                errors.add("Seed user platform_role mismatch: " + expected.username());
            }
            if (!"ACTIVE".equals(actual.get("status"))) {
                errors.add("Seed user is not ACTIVE: " + expected.username());
            }
        }

        List<Map<String, Object>> demoStores = jdbcTemplate.queryForList(
                "SELECT id, owner_id FROM stores WHERE store_type = 'DEMO' AND deleted_at IS NULL");
        int expectedMemberCount = plan.storeMembers().size();
        Integer actualMemberCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM store_members m JOIN stores s ON s.id = m.store_id "
                        + "WHERE s.store_type = 'DEMO' AND m.status = 'ACTIVE'", Integer.class);
        if (actualMemberCount == null || actualMemberCount != expectedMemberCount) {
            errors.add("Demo store member count expected " + expectedMemberCount + " but was " + actualMemberCount);
        }
        for (Map<String, Object> store : demoStores) {
            String storeId = String.valueOf(store.get("id"));
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT m.role, m.user_id, u.username, u.status FROM store_members m "
                            + "JOIN users u ON u.id = m.user_id WHERE m.store_id = ? AND m.status = 'ACTIVE'",
                    storeId);
            Map<String, List<Map<String, Object>>> byRole = new HashMap<>();
            Set<String> userIds = new HashSet<>();
            for (Map<String, Object> row : rows) {
                byRole.computeIfAbsent(String.valueOf(row.get("role")), ignored -> new ArrayList<>()).add(row);
                userIds.add(String.valueOf(row.get("user_id")));
            }
            Set<String> expectedRoles = Set.of("STORE_ADMIN", "OPS", "CS", "APPROVER");
            if (!byRole.keySet().equals(expectedRoles)) {
                errors.add("Store roles mismatch for store " + storeId);
                continue;
            }
            for (String role : expectedRoles) {
                if (byRole.get(role).size() != 1) {
                    errors.add("Store role " + role + " must have exactly one member in store " + storeId);
                }
            }
            if (userIds.size() != 4) {
                errors.add("Store roles must be held by four distinct users in store " + storeId);
            }
            Map<String, Object> admin = byRole.get("STORE_ADMIN").get(0);
            if (!String.valueOf(admin.get("user_id")).equals(String.valueOf(store.get("owner_id")))) {
                errors.add("Store owner_id must equal STORE_ADMIN user in store " + storeId);
            }
            Object opsId = byRole.get("OPS").get(0).get("user_id");
            Object approverId = byRole.get("APPROVER").get(0).get("user_id");
            if (opsId.equals(approverId) || admin.get("user_id").equals(approverId)) {
                errors.add("Applicant and approver must be distinct users in store " + storeId);
            }
        }

        for (SeedPlan.SeedUser user : plan.users()) {
            if (user.username().endsWith("_consumer")) {
                Integer bindings = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM store_members m JOIN users u ON u.id = m.user_id "
                                + "WHERE u.username = ?", Integer.class, user.username());
                if (bindings == null || bindings != 0) {
                    errors.add("Consumer must not have store_members binding: " + user.username());
                }
            }
        }
    }

    private void validateCategories(SeedPlan plan, List<String> errors) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, name, parent_id FROM categories");
        if (rows.size() != plan.categories().size()) {
            errors.add("Category count expected " + plan.categories().size() + " but was " + rows.size());
        }
        Map<String, Map<String, Object>> byId = new HashMap<>();
        for (Map<String, Object> row : rows) {
            byId.put(String.valueOf(row.get("id")), row);
        }
        Map<String, String> nameByKey = new HashMap<>();
        for (SeedPlan.SeedCategory category : plan.categories()) {
            nameByKey.put(category.categoryKey(), category.name());
        }
        Set<String> expectedNaturalKeys = new HashSet<>();
        for (SeedPlan.SeedCategory category : plan.categories()) {
            String parentName = category.parentKey() == null ? "ROOT" : nameByKey.get(category.parentKey());
            expectedNaturalKeys.add(category.name() + "|" + parentName);
        }
        Set<String> actualNaturalKeys = new HashSet<>();
        for (Map<String, Object> row : rows) {
            String id = String.valueOf(row.get("id"));
            String name = String.valueOf(row.get("name"));
            String parentId = row.get("parent_id") == null ? null : String.valueOf(row.get("parent_id"));
            String parentName = "ROOT";
            int depth = 1;
            String cursor = parentId;
            Set<String> seen = new HashSet<>();
            while (cursor != null) {
                if (!seen.add(cursor)) {
                    errors.add("Category cycle detected at " + name);
                    break;
                }
                Map<String, Object> parent = byId.get(cursor);
                if (parent == null) {
                    errors.add("Category references missing parent: " + name);
                    break;
                }
                depth++;
                parentName = String.valueOf(parent.get("name"));
                cursor = parent.get("parent_id") == null ? null : String.valueOf(parent.get("parent_id"));
            }
            if (depth > 2) {
                errors.add("Category hierarchy deeper than two levels: " + name);
            }
            actualNaturalKeys.add(name + "|" + parentName);
        }
        if (!expectedNaturalKeys.equals(actualNaturalKeys)) {
            errors.add("Category hierarchy does not match expected seed taxonomy");
        }
    }

    private void validateProductsAndSkus(SeedPlan plan, List<String> errors) {
        Integer productCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM products p JOIN stores s ON s.id = p.store_id "
                        + "WHERE s.store_type = 'DEMO' AND s.deleted_at IS NULL AND p.deleted_at IS NULL",
                Integer.class);
        if (productCount == null || productCount != plan.products().size()) {
            errors.add("Product count expected " + plan.products().size() + " but was " + productCount);
        }
        List<Map<String, Object>> perStoreProducts = jdbcTemplate.queryForList(
                "SELECT s.name, COUNT(*) AS c FROM products p JOIN stores s ON s.id = p.store_id "
                        + "WHERE s.store_type = 'DEMO' AND s.deleted_at IS NULL AND p.deleted_at IS NULL "
                        + "GROUP BY s.id, s.name");
        if (perStoreProducts.size() != plan.storeCount()) {
            errors.add("Expected products in exactly " + plan.storeCount() + " DEMO stores");
        }
        for (Map<String, Object> row : perStoreProducts) {
            if (((Number) row.get("c")).longValue() != plan.productsPerStore()) {
                errors.add("Products per store expected " + plan.productsPerStore() + " for " + row.get("name")
                        + " but was " + row.get("c"));
            }
        }
        Integer invalidProducts = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM products p JOIN stores s ON s.id = p.store_id "
                        + "WHERE s.store_type = 'DEMO' AND s.deleted_at IS NULL AND p.deleted_at IS NULL "
                        + "AND (p.status <> 'ONLINE' OR p.compliance_status <> 'PASS' "
                        + "OR p.current_version_no <> 1 OR p.risk_level <> 'NONE')",
                Integer.class);
        if (invalidProducts == null || invalidProducts != 0) {
            errors.add("Products have invalid initial status/version fields: " + invalidProducts);
        }
        List<Map<String, Object>> products = jdbcTemplate.queryForList(
                "SELECT p.id, p.title, p.images_json FROM products p JOIN stores s ON s.id = p.store_id "
                        + "WHERE s.store_type = 'DEMO' AND s.deleted_at IS NULL AND p.deleted_at IS NULL");
        for (Map<String, Object> product : products) {
            String title = String.valueOf(product.get("title"));
            if (title.codePointCount(0, title.length()) > catalog.titleMaxChars()) {
                errors.add("Product title exceeds max chars: " + product.get("id"));
            }
            String imagesJson = String.valueOf(product.get("images_json"));
            try {
                JsonNode images = objectMapper.readTree(imagesJson);
                if (!images.isArray() || images.isEmpty()) {
                    errors.add("Product has no local placeholder image: " + product.get("id"));
                } else {
                    for (JsonNode image : images) {
                        String path = image.asText();
                        if (!path.startsWith("/seed/placeholders/") || !new ClassPathResource("static" + path).exists()) {
                            errors.add("Product image path is not a known local placeholder: " + path);
                        }
                        if (EXTERNAL_URL.matcher(path).find()) {
                            errors.add("Product image must not reference external URL: " + path);
                        }
                    }
                }
            } catch (IOException ex) {
                errors.add("Product images_json is invalid JSON for " + product.get("id"));
            }
        }

        Integer versionCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_versions v JOIN products p ON p.id = v.product_id "
                        + "JOIN stores s ON s.id = p.store_id WHERE s.store_type = 'DEMO' "
                        + "AND v.version_no = 1 AND v.source = 'CREATE'", Integer.class);
        if (versionCount == null || versionCount != plan.products().size()) {
            errors.add("Product version v1 count expected " + plan.products().size() + " but was " + versionCount);
        }
        Integer missingSeedMeta = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_versions v JOIN products p ON p.id = v.product_id "
                        + "JOIN stores s ON s.id = p.store_id WHERE s.store_type = 'DEMO' AND v.version_no = 1 "
                        + "AND (JSON_EXTRACT(v.snapshot_json, '$.seed_meta.seed_version') IS NULL "
                        + "OR JSON_UNQUOTE(JSON_EXTRACT(v.snapshot_json, '$.seed_meta.seed_source')) "
                        + "NOT IN ('DUMMYJSON_PATTERN','SYNTHETIC'))", Integer.class);
        if (missingSeedMeta == null || missingSeedMeta != 0) {
            errors.add("Product versions missing seed_meta metadata: " + missingSeedMeta);
        }

        Integer skuCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_skus sk JOIN products p ON p.id = sk.product_id "
                        + "JOIN stores s ON s.id = p.store_id WHERE s.store_type = 'DEMO' "
                        + "AND s.deleted_at IS NULL AND p.deleted_at IS NULL AND sk.deleted_at IS NULL",
                Integer.class);
        int expectedSkus = plan.products().stream().mapToInt(p -> p.skus().size()).sum();
        if (skuCount == null || skuCount != expectedSkus) {
            errors.add("SKU count expected " + expectedSkus + " but was " + skuCount);
        }
        if (skuCount == null || skuCount < 300 || skuCount > 1500) {
            errors.add("SKU total must be within 300-1500 but was " + skuCount);
        }
        java.util.Map<String, Integer> expectedSkusByStore = new java.util.HashMap<>();
        for (SeedPlan.SeedProduct product : plan.products()) {
            expectedSkusByStore.merge(product.storeKey(), product.skus().size(), Integer::sum);
        }
        List<Map<String, Object>> perStoreSkus = jdbcTemplate.queryForList(
                "SELECT s.name, COUNT(*) AS c FROM product_skus sk JOIN products p ON p.id = sk.product_id "
                        + "JOIN stores s ON s.id = p.store_id WHERE s.store_type = 'DEMO' "
                        + "AND s.deleted_at IS NULL AND p.deleted_at IS NULL AND sk.deleted_at IS NULL "
                        + "GROUP BY s.id, s.name");
        if (perStoreSkus.size() != plan.storeCount()) {
            errors.add("Expected SKUs in exactly " + plan.storeCount() + " DEMO stores");
        }
        int expectedPerStore = expectedSkusByStore.values().stream().findFirst().orElse(0);
        for (Map<String, Object> row : perStoreSkus) {
            if (((Number) row.get("c")).longValue() != expectedPerStore) {
                errors.add("SKUs per store expected " + expectedPerStore + " for " + row.get("name")
                        + " but was " + row.get("c"));
            }
        }
        Integer badSkuRanges = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM (SELECT sk.product_id, COUNT(*) AS c FROM product_skus sk "
                        + "JOIN products p ON p.id = sk.product_id JOIN stores s ON s.id = p.store_id "
                        + "WHERE s.store_type = 'DEMO' AND sk.deleted_at IS NULL "
                        + "GROUP BY sk.product_id HAVING c < ? OR c > ?) t",
                Integer.class, plan.minSkusPerProduct(), plan.maxSkusPerProduct());
        if (badSkuRanges == null || badSkuRanges != 0) {
            errors.add("Products with SKU count outside configured range: " + badSkuRanges);
        }
        Integer invalidSkus = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_skus sk JOIN products p ON p.id = sk.product_id "
                        + "JOIN stores s ON s.id = p.store_id WHERE s.store_type = 'DEMO' "
                        + "AND (sk.price_cents <= 0 OR sk.cost_cents < 0 OR sk.price_cents < sk.cost_cents "
                        + "OR sk.status <> 'ACTIVE')", Integer.class);
        if (invalidSkus == null || invalidSkus != 0) {
            errors.add("SKUs with invalid price/cost/status: " + invalidSkus);
        }
    }

    private void validateInventory(SeedPlan plan, List<String> errors) {
        Integer inventoryCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory i JOIN product_skus sk ON sk.id = i.sku_id "
                        + "JOIN products p ON p.id = sk.product_id JOIN stores s ON s.id = p.store_id "
                        + "WHERE s.store_type = 'DEMO'", Integer.class);
        int expectedSkus = plan.products().stream().mapToInt(p -> p.skus().size()).sum();
        if (inventoryCount == null || inventoryCount != expectedSkus) {
            errors.add("Inventory count expected " + expectedSkus + " but was " + inventoryCount);
        }
        Integer missingInventory = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_skus sk JOIN products p ON p.id = sk.product_id "
                        + "JOIN stores s ON s.id = p.store_id LEFT JOIN inventory i ON i.sku_id = sk.id "
                        + "WHERE s.store_type = 'DEMO' AND i.id IS NULL", Integer.class);
        if (missingInventory == null || missingInventory != 0) {
            errors.add("SKUs missing inventory rows: " + missingInventory);
        }
        Integer invalidInventory = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory i WHERE i.on_hand < 0 OR i.reserved < 0 OR i.locked < 0 "
                        + "OR i.on_hand - i.reserved - i.locked < 0 OR i.reserved <> 0 OR i.locked <> 0",
                Integer.class);
        if (invalidInventory == null || invalidInventory != 0) {
            errors.add("Inventory invariant violations: " + invalidInventory);
        }
        Integer logCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory_logs l JOIN product_skus sk ON sk.id = l.sku_id "
                        + "JOIN products p ON p.id = sk.product_id JOIN stores s ON s.id = p.store_id "
                        + "WHERE s.store_type = 'DEMO' AND l.change_type = 'SEED_INIT' "
                        + "AND l.biz_type = 'SEED_INIT' AND l.source = 'SEED'", Integer.class);
        if (logCount == null || logCount != expectedSkus) {
            errors.add("Initial inventory log count expected " + expectedSkus + " but was " + logCount);
        }
        Integer missingLogs = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_skus sk JOIN products p ON p.id = sk.product_id "
                        + "JOIN stores s ON s.id = p.store_id LEFT JOIN inventory_logs l "
                        + "ON l.sku_id = sk.id AND l.change_type = 'SEED_INIT' AND l.biz_type = 'SEED_INIT' "
                        + "AND l.source = 'SEED' WHERE s.store_type = 'DEMO' AND l.id IS NULL", Integer.class);
        if (missingLogs == null || missingLogs != 0) {
            errors.add("SKUs missing initial SEED_INIT log: " + missingLogs);
        }
        Integer badLogs = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory_logs l JOIN inventory i ON i.sku_id = l.sku_id "
                        + "WHERE l.change_type = 'SEED_INIT' AND l.biz_type = 'SEED_INIT' AND l.source = 'SEED' "
                        + "AND (l.delta_on_hand <> i.on_hand OR l.delta_reserved <> 0 OR l.delta_locked <> 0 "
                        + "OR CAST(JSON_EXTRACT(l.after_json, '$.on_hand') AS SIGNED) <> i.on_hand "
                        + "OR CAST(JSON_EXTRACT(l.after_json, '$.reserved') AS SIGNED) <> i.reserved "
                        + "OR CAST(JSON_EXTRACT(l.after_json, '$.locked') AS SIGNED) <> i.locked "
                        + "OR CAST(JSON_EXTRACT(l.before_json, '$.on_hand') AS SIGNED) <> 0 "
                        + "OR CAST(JSON_EXTRACT(l.before_json, '$.reserved') AS SIGNED) <> 0 "
                        + "OR CAST(JSON_EXTRACT(l.before_json, '$.locked') AS SIGNED) <> 0)",
                Integer.class);
        if (badLogs == null || badLogs != 0) {
            errors.add("Initial inventory logs inconsistent with inventory: " + badLogs);
        }
    }

    private void validatePolicies(SeedPlan plan, List<String> errors) {
        SeedCatalog.InventoryDefaults defaults = catalog.inventoryDefaults();
        int expectedSkus = plan.products().stream().mapToInt(p -> p.skus().size()).sum();
        Integer policyCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory_policies pol JOIN product_skus sk ON sk.id = pol.sku_id "
                        + "JOIN products p ON p.id = sk.product_id JOIN stores s ON s.id = p.store_id "
                        + "WHERE s.store_type = 'DEMO'", Integer.class);
        if (policyCount == null || policyCount != expectedSkus) {
            errors.add("Inventory policy count expected " + expectedSkus + " but was " + policyCount);
        }
        Integer missingPolicies = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_skus sk JOIN products p ON p.id = sk.product_id "
                        + "JOIN stores s ON s.id = p.store_id LEFT JOIN inventory_policies pol "
                        + "ON pol.sku_id = sk.id AND pol.store_id = sk.store_id "
                        + "WHERE s.store_type = 'DEMO' AND pol.id IS NULL", Integer.class);
        if (missingPolicies == null || missingPolicies != 0) {
            errors.add("SKUs missing inventory policies: " + missingPolicies);
        }
        Integer badPolicies = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory_policies pol JOIN product_skus sk ON sk.id = pol.sku_id "
                        + "WHERE pol.store_id <> sk.store_id OR pol.safety_stock <> ? OR pol.lead_time_days <> ? "
                        + "OR pol.safety_cover_days <> ? OR pol.near_stockout_days <> ? "
                        + "OR pol.slow_moving_days <> ? OR pol.slow_moving_min_available <> ?",
                Integer.class,
                defaults.safetyStock(), defaults.leadTimeDays(), defaults.safetyCoverDays(),
                defaults.nearStockoutDays(), defaults.slowMovingDays(), defaults.slowMovingMinAvailable());
        if (badPolicies == null || badPolicies != 0) {
            errors.add("Inventory policies not aligned with config defaults: " + badPolicies);
        }
    }

    private void validateStoreConfigs(SeedPlan plan, List<String> errors) {
        List<Map<String, Object>> stores = jdbcTemplate.queryForList(
                "SELECT id FROM stores WHERE store_type = 'DEMO' AND deleted_at IS NULL");
        Map<String, String> expectedByType = catalog.configJsonByType();
        for (Map<String, Object> store : stores) {
            String storeId = String.valueOf(store.get("id"));
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT config_type, config_json FROM store_configs WHERE store_id = ?", storeId);
            Map<String, String> actualByType = new HashMap<>();
            for (Map<String, Object> row : rows) {
                actualByType.put(String.valueOf(row.get("config_type")), String.valueOf(row.get("config_json")));
            }
            if (!actualByType.keySet().equals(expectedByType.keySet())) {
                errors.add("Store config types mismatch for store " + storeId);
                continue;
            }
            for (Map.Entry<String, String> expected : expectedByType.entrySet()) {
                try {
                    JsonNode expectedNode = objectMapper.readTree(expected.getValue());
                    JsonNode actualNode = objectMapper.readTree(actualByType.get(expected.getKey()));
                    if (!expectedNode.equals(actualNode)) {
                        errors.add("Store config values differ from defaults for store " + storeId
                                + " type " + expected.getKey());
                    }
                } catch (IOException ex) {
                    errors.add("Invalid store config JSON for store " + storeId + " type " + expected.getKey());
                }
            }
        }
    }

    private void validatePii(List<String> errors) {
        List<Map<String, Object>> users = jdbcTemplate.queryForList(
                "SELECT username, nickname FROM users");
        for (Map<String, Object> user : users) {
            checkNoPii("user " + user.get("username"), String.valueOf(user.get("username")), errors);
            checkNoPii("nickname " + user.get("username"), String.valueOf(user.get("nickname")), errors);
        }
        List<Map<String, Object>> products = jdbcTemplate.queryForList(
                "SELECT id, title, brand, description FROM products");
        for (Map<String, Object> product : products) {
            checkNoPii("product " + product.get("id"), String.valueOf(product.get("title")), errors);
            checkNoPii("product " + product.get("id"), String.valueOf(product.get("brand")), errors);
            checkNoPii("product " + product.get("id"), String.valueOf(product.get("description")), errors);
        }
    }

    private static void checkNoPii(String label, String value, List<String> errors) {
        if (value == null) {
            return;
        }
        if (EMAIL.matcher(value).find() || PHONE.matcher(value).find() || ID_CARD.matcher(value).find()) {
            errors.add("Possible real PII pattern detected in " + label);
        }
    }
}
