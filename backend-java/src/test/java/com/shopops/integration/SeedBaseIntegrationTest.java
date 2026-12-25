package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.id.UuidV7;
import com.shopops.seed.SeedConflictException;
import com.shopops.seed.SeedRequest;
import com.shopops.seed.SeedService;
import com.shopops.seed.SeedSummary;
import com.shopops.seed.catalog.SeedCatalog;
import com.shopops.seed.password.SeedPasswordHasher;
import com.shopops.support.AbstractIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SeedBaseIntegrationTest extends AbstractIntegrationTest {
    private static final String TEST_PASSWORD = "test-only-seed-password-123";
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");

    @Autowired
    private SeedService seedService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private SeedCatalog catalog;

    @Autowired
    private SeedPasswordHasher passwordHasher;

    @BeforeEach
    @AfterEach
    void cleanSeedTables() {
        jdbcTemplate.update("DELETE FROM inventory_logs");
        jdbcTemplate.update("DELETE FROM inventory_policies");
        jdbcTemplate.update("DELETE FROM inventory");
        jdbcTemplate.update("DELETE FROM product_versions");
        jdbcTemplate.update("DELETE FROM product_compliance_checks");
        jdbcTemplate.update("DELETE FROM product_skus");
        jdbcTemplate.update("DELETE FROM products");
        jdbcTemplate.update("DELETE FROM categories");
        jdbcTemplate.update("DELETE FROM store_configs");
        jdbcTemplate.update("DELETE FROM store_members");
        jdbcTemplate.update("DELETE FROM stores");
        jdbcTemplate.update("DELETE FROM users");
    }

    private SeedRequest request() {
        return new SeedRequest("t05-base-v1", 20261225L, 3, 100, 1, 5, 12, TEST_PASSWORD, "test");
    }

    @Test
    void freshDatabaseSeedsAllBaseDataAndInvariants() throws Exception {
        SeedSummary summary = seedService.execute(request());

        assertTrue(summary.validationPassed());
        Map<String, Long> expectedCreated = new LinkedHashMap<>();
        expectedCreated.put("users", 16L);
        expectedCreated.put("stores", 3L);
        expectedCreated.put("store_members", 12L);
        expectedCreated.put("categories", 30L);
        expectedCreated.put("products", 300L);
        expectedCreated.put("product_skus", 900L);
        expectedCreated.put("product_versions", 300L);
        expectedCreated.put("inventory", 900L);
        expectedCreated.put("inventory_logs", 900L);
        expectedCreated.put("inventory_policies", 900L);
        expectedCreated.put("store_configs", 39L);
        for (Map.Entry<String, Long> entry : expectedCreated.entrySet()) {
            SeedSummary.EntityCount count = summary.counts().get(entry.getKey());
            assertNotNull(count, "missing summary count " + entry.getKey());
            assertEquals(entry.getValue(), count.created(), entry.getKey() + " created");
            assertEquals(0L, count.existing(), entry.getKey() + " existing");
        }
        assertFalse(summary.toDisplayString().contains(TEST_PASSWORD));

        // Stores: exactly 3 DEMO stores.
        List<Map<String, Object>> stores = jdbcTemplate.queryForList(
                "SELECT id, name, owner_id, timezone, status, store_type, seed_version, eval_run_id "
                        + "FROM stores ORDER BY name");
        assertEquals(3, stores.size());
        for (Map<String, Object> store : stores) {
            assertEquals("DEMO", store.get("store_type"));
            assertEquals("ACTIVE", store.get("status"));
            assertEquals("Asia/Shanghai", store.get("timezone"));
            assertEquals("t05-base-v1", store.get("seed_version"));
            assertEquals(null, store.get("eval_run_id"));
        }

        // Platform admin + 12 staff + 3 global consumers.
        assertEquals(16, count("SELECT COUNT(*) FROM users"));
        assertEquals(1, count("SELECT COUNT(*) FROM users WHERE platform_role = 'PLATFORM_ADMIN' AND deleted_at IS NULL"));
        assertEquals(1, count("SELECT COUNT(*) FROM users WHERE username = 'platform_admin'"));
        assertEquals(12, count("SELECT COUNT(*) FROM store_members"));
        List<String> consumers = jdbcTemplate.queryForList(
                "SELECT username FROM users WHERE username LIKE 'demo_s%_consumer' ORDER BY username", String.class);
        assertEquals(3, consumers.size());
        for (String consumer : consumers) {
            assertEquals(0, count("SELECT COUNT(*) FROM store_members m JOIN users u ON u.id = m.user_id "
                    + "WHERE u.username = ?", consumer), consumer + " must have no store_members record");
            assertEquals(0, count("SELECT COUNT(*) FROM store_members m JOIN users u ON u.id = m.user_id "
                    + "WHERE u.username = ? AND m.role IS NOT NULL", consumer));
        }
        // Consumers are platform-level users: assert no (consumer, store) binding exists for any DEMO store
        // pair, and all 3 DEMO stores are ACTIVE/consumable; T06+ APIs must not restrict consumers to a store.
        assertEquals(3, stores.size());
        for (String consumer : consumers) {
            for (Map<String, Object> store : stores) {
                assertEquals(0, count("SELECT COUNT(*) FROM store_members m JOIN users u ON u.id = m.user_id "
                                + "WHERE m.store_id = ? AND u.username = ?", store.get("id"), consumer),
                        consumer + " must not be bound to store " + store.get("name"));
            }
        }
        assertEquals(3, count("SELECT COUNT(*) FROM stores WHERE store_type = 'DEMO' AND status = 'ACTIVE' "
                + "AND deleted_at IS NULL"));

        // Each demo store has exactly 4 distinct staff roles; no self-approval conflict.
        for (Map<String, Object> store : stores) {
            String storeId = String.valueOf(store.get("id"));
            List<Map<String, Object>> members = jdbcTemplate.queryForList(
                    "SELECT m.role, m.user_id, u.username FROM store_members m JOIN users u ON u.id = m.user_id "
                            + "WHERE m.store_id = ? AND m.status = 'ACTIVE' ORDER BY m.role", storeId);
            assertEquals(4, members.size());
            Map<String, String> byRole = new HashMap<>();
            Set<String> userIds = new HashSet<>();
            for (Map<String, Object> member : members) {
                byRole.put(String.valueOf(member.get("role")), String.valueOf(member.get("user_id")));
                userIds.add(String.valueOf(member.get("user_id")));
            }
            assertEquals(Set.of("STORE_ADMIN", "OPS", "CS", "APPROVER"), byRole.keySet());
            assertEquals(4, userIds.size());
            assertEquals(store.get("owner_id"), byRole.get("STORE_ADMIN"));
            assertFalse(byRole.get("OPS").equals(byRole.get("APPROVER")));
            assertFalse(byRole.get("STORE_ADMIN").equals(byRole.get("APPROVER")));
            assertFalse(byRole.get("CS").equals(byRole.get("APPROVER")));
        }

        // Password hashes use BCrypt cost 12, match the seed password and never equal plaintext.
        List<String> hashes = jdbcTemplate.queryForList("SELECT password_hash FROM users ORDER BY username", String.class);
        assertEquals(16, hashes.size());
        assertEquals(16, new HashSet<>(hashes).size());
        for (String hash : hashes) {
            assertTrue(hash.startsWith("$2a$12$") || hash.startsWith("$2b$12$"));
            assertFalse(TEST_PASSWORD.equals(hash));
            assertTrue(passwordHasher.matches(TEST_PASSWORD, hash));
        }

        // Categories: 30 total = 6 roots + 24 leaves, no cycles.
        assertEquals(30, count("SELECT COUNT(*) FROM categories"));
        assertEquals(6, count("SELECT COUNT(*) FROM categories WHERE parent_id IS NULL"));
        assertEquals(24, count("SELECT COUNT(*) FROM categories WHERE parent_id IS NOT NULL"));
        assertEquals(0, count("SELECT COUNT(*) FROM categories c LEFT JOIN categories p ON p.id = c.parent_id "
                + "WHERE c.parent_id IS NOT NULL AND p.id IS NULL"));

        // Products: 300 total, 100 per store, ONLINE/PASS/NONE, version 1, local images.
        assertEquals(300, count("SELECT COUNT(*) FROM products"));
        List<Map<String, Object>> perStoreProducts = jdbcTemplate.queryForList(
                "SELECT store_id, COUNT(*) AS c FROM products GROUP BY store_id");
        assertEquals(3, perStoreProducts.size());
        perStoreProducts.forEach(row -> assertEquals(100, ((Number) row.get("c")).intValue()));
        assertEquals(300, count("SELECT COUNT(*) FROM products WHERE status = 'ONLINE' AND compliance_status = 'PASS' "
                + "AND risk_level = 'NONE' AND current_version_no = 1 AND deleted_at IS NULL"));
        List<String> titles = jdbcTemplate.queryForList("SELECT title FROM products", String.class);
        for (String title : titles) {
            assertTrue(title.codePointCount(0, title.length()) <= catalog.titleMaxChars());
        }
        List<String> images = jdbcTemplate.queryForList("SELECT images_json FROM products", String.class);
        for (String imagesJson : images) {
            JsonNode node = objectMapper.readTree(imagesJson);
            assertTrue(node.isArray() && !node.isEmpty());
            for (JsonNode image : node) {
                String path = image.asText();
                assertTrue(path.startsWith("/seed/placeholders/"));
                assertTrue(new ClassPathResource("static" + path).exists(), "missing placeholder " + path);
            }
        }
        assertEquals(300, count("SELECT COUNT(*) FROM product_versions WHERE version_no = 1 AND source = 'CREATE'"));
        assertEquals(0, count("SELECT COUNT(*) FROM product_versions "
                + "WHERE JSON_EXTRACT(snapshot_json, '$.seed_meta.seed_version') IS NULL "
                + "OR JSON_UNQUOTE(JSON_EXTRACT(snapshot_json, '$.seed_meta.seed_source')) "
                + "NOT IN ('DUMMYJSON_PATTERN','SYNTHETIC')"));

        // SKUs: 900 total, 1-5 per product, sane prices.
        assertEquals(900, count("SELECT COUNT(*) FROM product_skus"));
        List<Map<String, Object>> perStoreSkus = jdbcTemplate.queryForList(
                "SELECT s.id, COUNT(*) AS c FROM product_skus sk JOIN products p ON p.id = sk.product_id "
                        + "JOIN stores s ON s.id = p.store_id WHERE s.store_type = 'DEMO' GROUP BY s.id");
        assertEquals(3, perStoreSkus.size());
        perStoreSkus.forEach(row -> assertEquals(300, ((Number) row.get("c")).intValue()));
        assertEquals(0, count("SELECT COUNT(*) FROM (SELECT product_id, COUNT(*) AS c FROM product_skus "
                + "GROUP BY product_id HAVING c < 1 OR c > 5) t"));
        assertEquals(0, count("SELECT COUNT(*) FROM product_skus WHERE price_cents <= 0 OR cost_cents < 0 "
                + "OR price_cents < cost_cents OR status <> 'ACTIVE'"));

        // Inventory, initial logs, policies and store configs.
        assertEquals(900, count("SELECT COUNT(*) FROM inventory"));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory WHERE on_hand < 0 OR reserved < 0 OR locked < 0 "
                + "OR on_hand - reserved - locked < 0 OR reserved <> 0 OR locked <> 0"));
        assertEquals(900, count("SELECT COUNT(*) FROM inventory_logs WHERE change_type = 'SEED_INIT' "
                + "AND biz_type = 'SEED_INIT' AND source = 'SEED'"));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_logs l JOIN inventory i ON i.sku_id = l.sku_id "
                + "WHERE l.change_type = 'SEED_INIT' AND (l.delta_on_hand <> i.on_hand "
                + "OR CAST(JSON_EXTRACT(l.after_json, '$.on_hand') AS SIGNED) <> i.on_hand "
                + "OR CAST(JSON_EXTRACT(l.before_json, '$.on_hand') AS SIGNED) <> 0)"));
        assertEquals(900, count("SELECT COUNT(*) FROM inventory_policies"));
        SeedCatalog.InventoryDefaults defaults = catalog.inventoryDefaults();
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_policies WHERE safety_stock <> ? "
                        + "OR lead_time_days <> ? OR safety_cover_days <> ? OR near_stockout_days <> ? "
                        + "OR slow_moving_days <> ? OR slow_moving_min_available <> ?",
                defaults.safetyStock(), defaults.leadTimeDays(), defaults.safetyCoverDays(),
                defaults.nearStockoutDays(), defaults.slowMovingDays(), defaults.slowMovingMinAvailable()));
        assertEquals(39, count("SELECT COUNT(*) FROM store_configs"));
        for (Map<String, Object> store : stores) {
            String storeId = String.valueOf(store.get("id"));
            List<Map<String, Object>> configs = jdbcTemplate.queryForList(
                    "SELECT config_type, config_json FROM store_configs WHERE store_id = ?", storeId);
            assertEquals(catalog.configJsonByType().size(), configs.size());
            Map<String, String> byType = new HashMap<>();
            for (Map<String, Object> config : configs) {
                byType.put(String.valueOf(config.get("config_type")), String.valueOf(config.get("config_json")));
            }
            for (Map.Entry<String, String> expected : catalog.configJsonByType().entrySet()) {
                assertEquals(objectMapper.readTree(expected.getValue()),
                        objectMapper.readTree(byType.get(expected.getKey())),
                        "config mismatch for " + store.get("name") + " " + expected.getKey());
            }
        }

        // No PII patterns in synthetic seed text.
        for (Map<String, Object> user : jdbcTemplate.queryForList("SELECT username, nickname FROM users")) {
            assertNoPii(String.valueOf(user.get("username")));
            assertNoPii(String.valueOf(user.get("nickname")));
        }
        for (Map<String, Object> product : jdbcTemplate.queryForList(
                "SELECT title, brand, description FROM products")) {
            assertNoPii(String.valueOf(product.get("title")));
            assertNoPii(String.valueOf(product.get("brand")));
            assertNoPii(String.valueOf(product.get("description")));
        }

        Path dataSources = Path.of("..", "docs", "data-sources.md");
        assertTrue(Files.exists(dataSources), "docs/data-sources.md must exist");
        String doc = Files.readString(dataSources);
        assertTrue(doc.contains("DummyJSON"));
        assertTrue(doc.contains("MIT"));
        assertTrue(doc.contains("字段映射"));
        assertTrue(doc.contains("分发方式"));
    }

    @Test
    void rerunIsIdempotentAndPreservesExistingData() {
        seedService.execute(request());
        jdbcTemplate.update("UPDATE product_skus SET price_cents = price_cents + 123 "
                + "WHERE sku_code = 'DEMO-S1-P001-S1'");
        jdbcTemplate.update("UPDATE users SET nickname = '运营手工修改昵称' WHERE username = 'demo_s1_ops'");
        long modifiedPrice = jdbcTemplate.queryForObject(
                "SELECT price_cents FROM product_skus WHERE sku_code = 'DEMO-S1-P001-S1'", Long.class);
        List<String> before = businessSnapshot(true);

        SeedSummary second = seedService.execute(request());
        assertTrue(second.validationPassed());
        for (Map.Entry<String, SeedSummary.EntityCount> entry : second.counts().entrySet()) {
            assertEquals(0L, entry.getValue().created(), entry.getKey() + " created on rerun");
            assertTrue(entry.getValue().existing() > 0, entry.getKey() + " existing on rerun");
        }
        assertEquals(16, second.counts().get("users").existing());
        assertEquals(3, second.counts().get("stores").existing());
        assertEquals(300, second.counts().get("products").existing());
        assertEquals(900, second.counts().get("product_skus").existing());
        assertEquals(900, second.counts().get("inventory_logs").existing());

        assertEquals(before, businessSnapshot(true), "rerun must not mutate existing business data");
        assertEquals(modifiedPrice, jdbcTemplate.queryForObject(
                "SELECT price_cents FROM product_skus WHERE sku_code = 'DEMO-S1-P001-S1'", Long.class));
        assertEquals("运营手工修改昵称", jdbcTemplate.queryForObject(
                "SELECT nickname FROM users WHERE username = 'demo_s1_ops'", String.class));
        assertEquals(900, count("SELECT COUNT(*) FROM inventory_logs"));
    }

    @Test
    void sameSeedProducesSameBusinessDistributionOnCleanDatabase() {
        seedService.execute(request());
        List<String> first = businessSnapshot(false);

        cleanSeedTables();
        SeedSummary second = seedService.execute(request());
        assertTrue(second.validationPassed());
        assertEquals(16, second.counts().get("users").created());
        assertEquals(900, second.counts().get("product_skus").created());

        List<String> replays = businessSnapshot(false);
        assertEquals(first, replays, "same seed/params must reproduce identical business distribution");
    }

    @Test
    void invalidRequestsAndKeyConflictsFailWithoutPartialWrites() {
        SeedRequest blankPassword = new SeedRequest("t05-base-v1", 20261225L, 3, 100, 1, 5, 12, "  ", "test");
        assertThrows(IllegalArgumentException.class, () -> seedService.execute(blankPassword));

        SeedRequest placeholderPassword = new SeedRequest("t05-base-v1", 20261225L, 3, 100, 1, 5, 12,
                "change-me-seed-password", "test");
        assertThrows(IllegalArgumentException.class, () -> seedService.execute(placeholderPassword));

        SeedRequest prodEnv = new SeedRequest("t05-base-v1", 20261225L, 3, 100, 1, 5, 12, TEST_PASSWORD, "prod");
        assertThrows(IllegalArgumentException.class, () -> seedService.execute(prodEnv));
        assertEquals(0, count("SELECT COUNT(*) FROM users"));

        jdbcTemplate.update("INSERT INTO users (id, username, password_hash, nickname, status, platform_role) "
                        + "VALUES (?, 'platform_admin', 'not-a-seed-hash', '冲突账号', 'ACTIVE', 'NONE')",
                UuidV7.nextString());
        assertThrows(SeedConflictException.class, () -> seedService.execute(request()));
        assertEquals(1, count("SELECT COUNT(*) FROM users"));
        assertEquals(0, count("SELECT COUNT(*) FROM stores"));
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private static void assertNoPii(String value) {
        assertFalse(EMAIL.matcher(value).find(), "email-like value: " + value);
        assertFalse(PHONE.matcher(value).find(), "phone-like value: " + value);
    }

    private List<String> businessSnapshot(boolean includePasswordHash) {
        List<String> snapshot = new ArrayList<>();
        snapshot.addAll(rows("SELECT username, nickname, status, platform_role"
                + (includePasswordHash ? ", password_hash" : "")
                + " FROM users ORDER BY username"));
        snapshot.addAll(rows("SELECT name, timezone, status, store_type, seed_version, eval_run_id "
                + "FROM stores ORDER BY name"));
        snapshot.addAll(rows("SELECT s.name, u.username, m.role, m.status FROM store_members m "
                + "JOIN stores s ON s.id = m.store_id JOIN users u ON u.id = m.user_id "
                + "ORDER BY s.name, u.username"));
        snapshot.addAll(rows("SELECT c.name, COALESCE(p.name, 'ROOT'), c.status, c.sort_no FROM categories c "
                + "LEFT JOIN categories p ON p.id = c.parent_id ORDER BY c.name"));
        snapshot.addAll(rows("SELECT s.name, p.spu_code, c.name, p.title, p.brand, p.description, "
                + "p.selling_points_json, p.images_json, p.status, p.current_version_no, p.compliance_status, "
                + "p.risk_level FROM products p JOIN stores s ON s.id = p.store_id "
                + "JOIN categories c ON c.id = p.category_id ORDER BY s.name, p.spu_code"));
        snapshot.addAll(rows("SELECT sk.sku_code, p.spu_code, sk.spec_json, sk.price_cents, sk.cost_cents, sk.status "
                + "FROM product_skus sk JOIN products p ON p.id = sk.product_id ORDER BY sk.sku_code"));
        snapshot.addAll(rows("SELECT p.spu_code, v.version_no, v.snapshot_json, v.source FROM product_versions v "
                + "JOIN products p ON p.id = v.product_id ORDER BY p.spu_code, v.version_no"));
        snapshot.addAll(rows("SELECT sk.sku_code, i.on_hand, i.reserved, i.locked FROM inventory i "
                + "JOIN product_skus sk ON sk.id = i.sku_id ORDER BY sk.sku_code"));
        snapshot.addAll(rows("SELECT sk.sku_code, l.change_type, l.delta_on_hand, l.delta_reserved, l.delta_locked, "
                + "l.before_json, l.after_json, l.biz_type, l.source, l.trace_id FROM inventory_logs l "
                + "JOIN product_skus sk ON sk.id = l.sku_id ORDER BY sk.sku_code"));
        snapshot.addAll(rows("SELECT sk.sku_code, pol.safety_stock, pol.lead_time_days, pol.safety_cover_days, "
                + "pol.near_stockout_days, pol.slow_moving_days, pol.slow_moving_min_available "
                + "FROM inventory_policies pol JOIN product_skus sk ON sk.id = pol.sku_id ORDER BY sk.sku_code"));
        snapshot.addAll(rows("SELECT s.name, c.config_type, c.config_json FROM store_configs c "
                + "JOIN stores s ON s.id = c.store_id ORDER BY s.name, c.config_type"));
        return snapshot;
    }

    private List<String> rows(String sql) {
        List<String> rows = new ArrayList<>();
        jdbcTemplate.query(sql, rs -> {
            int columns = rs.getMetaData().getColumnCount();
            StringBuilder builder = new StringBuilder();
            for (int i = 1; i <= columns; i++) {
                Object value = rs.getObject(i);
                builder.append(value == null ? "<null>" : String.valueOf(value)).append('|');
            }
            rows.add(builder.toString());
        });
        return rows;
    }
}
