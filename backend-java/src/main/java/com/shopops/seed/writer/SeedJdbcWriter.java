package com.shopops.seed.writer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.id.UuidV7;
import com.shopops.seed.SeedConflictException;
import com.shopops.seed.SeedPlan;
import com.shopops.seed.SeedRequest;
import com.shopops.seed.SeedSummary;
import com.shopops.seed.password.SeedPasswordHasher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writes missing seed rows by stable business key. Existing rows are never overwritten; incompatible
 * key collisions raise SeedConflictException and roll back the whole transaction.
 */
@Component
public class SeedJdbcWriter {
    private final JdbcTemplate jdbcTemplate;
    private final SeedPasswordHasher passwordHasher;
    private final ObjectMapper objectMapper;

    public SeedJdbcWriter(JdbcTemplate jdbcTemplate, SeedPasswordHasher passwordHasher, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordHasher = passwordHasher;
        this.objectMapper = objectMapper;
    }

    public Map<String, SeedSummary.EntityCount> write(SeedPlan plan, SeedRequest request) {
        Map<String, Long> created = new LinkedHashMap<>();
        Map<String, Long> existing = new LinkedHashMap<>();
        for (String key : List.of("users", "stores", "store_members", "categories", "products",
                "product_skus", "product_versions", "inventory", "inventory_logs",
                "inventory_policies", "store_configs")) {
            created.put(key, 0L);
            existing.put(key, 0L);
        }

        Map<String, UserRow> existingUsers = loadUsers();
        Map<String, StoreRow> existingStores = loadStores();
        Map<String, MemberRow> existingMembers = loadMembers();
        Map<String, CategoryRow> existingCategories = loadCategories();
        Map<String, ProductRow> existingProducts = loadProducts();
        Map<String, SkuRow> existingSkus = loadSkus();
        Set<String> existingVersions = loadProductVersions();
        Set<String> existingInventorySkuIds = loadInventorySkuIds();
        Set<String> existingSeedLogSkuIds = loadSeedLogSkuIds();
        Set<String> existingPolicyKeys = loadInventoryPolicyKeys();
        Set<String> existingConfigKeys = loadStoreConfigKeys();

        List<Object[]> userBatch = new ArrayList<>();
        List<Object[]> storeBatch = new ArrayList<>();
        List<Object[]> memberBatch = new ArrayList<>();
        List<Object[]> categoryBatch = new ArrayList<>();
        List<Object[]> productBatch = new ArrayList<>();
        List<Object[]> skuBatch = new ArrayList<>();
        List<Object[]> versionBatch = new ArrayList<>();
        List<Object[]> inventoryBatch = new ArrayList<>();
        List<Object[]> inventoryLogBatch = new ArrayList<>();
        List<Object[]> policyBatch = new ArrayList<>();
        List<Object[]> configBatch = new ArrayList<>();

        Map<String, String> userIdByUsername = new LinkedHashMap<>();
        for (SeedPlan.SeedUser user : plan.users()) {
            UserRow row = existingUsers.get(user.username());
            if (row != null) {
                if (row.deletedAt() != null) {
                    throw new SeedConflictException("Seed username is soft-deleted: " + user.username());
                }
                if (!user.platformRole().equals(row.platformRole())) {
                    throw new SeedConflictException("Seed username has incompatible platform_role: " + user.username());
                }
                userIdByUsername.put(user.username(), row.id());
                existing.merge("users", 1L, Long::sum);
            } else {
                String id = UuidV7.nextString();
                userIdByUsername.put(user.username(), id);
                String passwordHash = passwordHasher.hash(request.seedPassword(), request.bcryptCost());
                userBatch.add(new Object[]{id, user.username(), passwordHash, user.nickname(),
                        user.status(), user.platformRole()});
                created.merge("users", 1L, Long::sum);
            }
        }

        Map<String, String> storeIdByKey = new LinkedHashMap<>();
        for (SeedPlan.SeedStore store : plan.stores()) {
            StoreRow row = existingStores.get(store.name());
            if (row != null) {
                if (row.deletedAt() != null || !"DEMO".equals(row.storeType())) {
                    throw new SeedConflictException("Seed store name is occupied by incompatible store: " + store.name());
                }
                storeIdByKey.put(store.storeKey(), row.id());
                existing.merge("stores", 1L, Long::sum);
            } else {
                String id = UuidV7.nextString();
                String ownerId = requireId(userIdByUsername, store.ownerUsername(), "store owner");
                storeIdByKey.put(store.storeKey(), id);
                storeBatch.add(new Object[]{id, ownerId, store.name(), store.timezone(), store.status(),
                        store.storeType(), store.seedVersion()});
                created.merge("stores", 1L, Long::sum);
            }
        }

        for (SeedPlan.SeedStoreMember member : plan.storeMembers()) {
            String storeId = requireId(storeIdByKey, member.storeKey(), "store member store");
            String userId = requireId(userIdByUsername, member.username(), "store member user");
            String key = storeId + "|" + userId;
            MemberRow row = existingMembers.get(key);
            if (row != null) {
                if (!member.role().equals(row.role())) {
                    throw new SeedConflictException("Store member role conflict for user " + member.username());
                }
                existing.merge("store_members", 1L, Long::sum);
            } else {
                memberBatch.add(new Object[]{UuidV7.nextString(), storeId, userId, member.role(), member.status()});
                created.merge("store_members", 1L, Long::sum);
            }
        }

        Map<String, String> categoryIdByKey = new LinkedHashMap<>();
        for (SeedPlan.SeedCategory category : plan.categories()) {
            String parentId = category.parentKey() == null ? null : requireId(categoryIdByKey, category.parentKey(), "category parent");
            String naturalKey = category.name() + "|" + (parentId == null ? "ROOT" : parentId);
            CategoryRow row = existingCategories.get(naturalKey);
            String id;
            if (row != null) {
                id = row.id();
                existing.merge("categories", 1L, Long::sum);
            } else {
                id = UuidV7.nextString();
                categoryBatch.add(new Object[]{id, category.name(), parentId, category.status(), category.sortNo()});
                created.merge("categories", 1L, Long::sum);
            }
            categoryIdByKey.put(category.categoryKey(), id);
        }

        Map<String, String> productIdByStoreSpu = new LinkedHashMap<>();
        for (SeedPlan.SeedProduct product : plan.products()) {
            String storeId = requireId(storeIdByKey, product.storeKey(), "product store");
            String categoryId = requireId(categoryIdByKey, product.categoryKey(), "product category");
            String productKey = storeId + "|" + product.spuCode();
            ProductRow existingProduct = existingProducts.get(productKey);
            String productId;
            if (existingProduct != null) {
                productId = existingProduct.id();
                existing.merge("products", 1L, Long::sum);
            } else {
                productId = UuidV7.nextString();
                String createdBy = requireId(userIdByUsername, product.createdByUsername(), "product creator");
                productBatch.add(new Object[]{
                        productId, storeId, product.spuCode(), categoryId, product.title(), product.brand(),
                        product.description(), json(product.sellingPoints()), json(product.images()),
                        product.status(), product.currentVersionNo(), product.complianceStatus(),
                        product.riskLevel(), createdBy, createdBy, 0L
                });
                existingProducts.put(productKey, new ProductRow(productId, storeId, product.spuCode()));
                created.merge("products", 1L, Long::sum);
            }
            productIdByStoreSpu.put(productKey, productId);

            String versionKey = productId + "|1";
            if (existingVersions.contains(versionKey)) {
                existing.merge("product_versions", 1L, Long::sum);
            } else {
                String operatorId = requireId(userIdByUsername, product.createdByUsername(), "product version operator");
                versionBatch.add(new Object[]{
                        UuidV7.nextString(), storeId, productId, 1, productSnapshotJson(product),
                        null, operatorId, "CREATE"
                });
                existingVersions.add(versionKey);
                created.merge("product_versions", 1L, Long::sum);
            }

            for (SeedPlan.SeedSku sku : product.skus()) {
                String skuKey = storeId + "|" + sku.skuCode();
                SkuRow existingSku = existingSkus.get(skuKey);
                String skuId;
                if (existingSku != null) {
                    if (!productId.equals(existingSku.productId())) {
                        throw new SeedConflictException("Seed SKU code belongs to another product: " + sku.skuCode());
                    }
                    skuId = existingSku.id();
                    existing.merge("product_skus", 1L, Long::sum);
                } else {
                    skuId = UuidV7.nextString();
                    skuBatch.add(new Object[]{
                            skuId, storeId, productId, sku.skuCode(), json(sku.spec()),
                            sku.priceCents(), sku.costCents(), sku.status(), 0L
                    });
                    existingSkus.put(skuKey, new SkuRow(skuId, productId));
                    created.merge("product_skus", 1L, Long::sum);
                }

                boolean inventoryExists = existingInventorySkuIds.contains(skuId);
                SeedPlan.SeedInventory inventory = findInventory(plan, sku.skuCode());
                SeedPlan.SeedInventoryLog log = findInventoryLog(plan, sku.skuCode());
                if (inventoryExists) {
                    existing.merge("inventory", 1L, Long::sum);
                    if (existingSeedLogSkuIds.contains(skuId)) {
                        existing.merge("inventory_logs", 1L, Long::sum);
                    }
                } else {
                    inventoryBatch.add(new Object[]{
                            UuidV7.nextString(), storeId, skuId,
                            inventory.onHand(), inventory.reserved(), inventory.locked(), 0L
                    });
                    created.merge("inventory", 1L, Long::sum);
                    String operatorId = requireId(userIdByUsername, log.operatorUsername(), "inventory log operator");
                    inventoryLogBatch.add(new Object[]{
                            UuidV7.nextString(), storeId, skuId, log.changeType(),
                            log.deltaOnHand(), log.deltaReserved(), log.deltaLocked(),
                            json(inventoryState(log.beforeOnHand(), log.beforeReserved(), log.beforeLocked())),
                            json(inventoryState(log.afterOnHand(), log.afterReserved(), log.afterLocked())),
                            log.bizType(), skuId, operatorId, log.source(), log.traceId()
                    });
                    created.merge("inventory_logs", 1L, Long::sum);
                    existingInventorySkuIds.add(skuId);
                    existingSeedLogSkuIds.add(skuId);
                }

                String policyKey = storeId + "|" + skuId;
                SeedPlan.SeedInventoryPolicy policy = findPolicy(plan, sku.skuCode());
                if (existingPolicyKeys.contains(policyKey)) {
                    existing.merge("inventory_policies", 1L, Long::sum);
                } else {
                    policyBatch.add(new Object[]{
                            UuidV7.nextString(), storeId, skuId,
                            policy.safetyStock(), policy.leadTimeDays(), policy.safetyCoverDays(),
                            policy.nearStockoutDays(), policy.slowMovingDays(),
                            policy.slowMovingMinAvailable(), 0L
                    });
                    existingPolicyKeys.add(policyKey);
                    created.merge("inventory_policies", 1L, Long::sum);
                }
            }
        }

        for (SeedPlan.SeedStoreConfig config : plan.storeConfigs()) {
            String storeId = requireId(storeIdByKey, config.storeKey(), "store config store");
            String key = storeId + "|" + config.configType();
            if (existingConfigKeys.contains(key)) {
                existing.merge("store_configs", 1L, Long::sum);
            } else {
                String updatedBy = requireId(userIdByUsername, config.updatedByUsername(), "store config updater");
                configBatch.add(new Object[]{
                        UuidV7.nextString(), storeId, config.configType(), config.configJson(), 0L, updatedBy
                });
                existingConfigKeys.add(key);
                created.merge("store_configs", 1L, Long::sum);
            }
        }

        batchInsert("INSERT INTO users (id, username, password_hash, nickname, status, platform_role) "
                + "VALUES (?, ?, ?, ?, ?, ?)", userBatch);
        batchInsert("INSERT INTO stores (id, owner_id, name, timezone, status, store_type, seed_version) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)", storeBatch);
        batchInsert("INSERT INTO store_members (id, store_id, user_id, role, status) "
                + "VALUES (?, ?, ?, ?, ?)", memberBatch);
        batchInsert("INSERT INTO categories (id, name, parent_id, status, sort_no) "
                + "VALUES (?, ?, ?, ?, ?)", categoryBatch);
        batchInsert("INSERT INTO products (id, store_id, spu_code, category_id, title, brand, description, "
                + "selling_points_json, images_json, status, current_version_no, compliance_status, risk_level, "
                + "created_by, updated_by, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", productBatch);
        batchInsert("INSERT INTO product_skus (id, store_id, product_id, sku_code, spec_json, price_cents, "
                + "cost_cents, status, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", skuBatch);
        batchInsert("INSERT INTO product_versions (id, store_id, product_id, version_no, snapshot_json, "
                + "compliance_json, operator_id, source) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", versionBatch);
        batchInsert("INSERT INTO inventory (id, store_id, sku_id, on_hand, reserved, locked, version) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)", inventoryBatch);
        batchInsert("INSERT INTO inventory_logs (id, store_id, sku_id, change_type, delta_on_hand, "
                + "delta_reserved, delta_locked, before_json, after_json, biz_type, biz_id, operator_id, "
                + "source, trace_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", inventoryLogBatch);
        batchInsert("INSERT INTO inventory_policies (id, store_id, sku_id, safety_stock, lead_time_days, "
                + "safety_cover_days, near_stockout_days, slow_moving_days, slow_moving_min_available, version) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", policyBatch);
        batchInsert("INSERT INTO store_configs (id, store_id, config_type, config_json, version, updated_by) "
                + "VALUES (?, ?, ?, ?, ?, ?)", configBatch);

        Map<String, SeedSummary.EntityCount> counts = new LinkedHashMap<>();
        for (String key : created.keySet()) {
            counts.put(key, new SeedSummary.EntityCount(created.get(key), existing.get(key)));
        }
        return counts;
    }

    private void batchInsert(String sql, List<Object[]> args) {
        if (!args.isEmpty()) {
            jdbcTemplate.batchUpdate(sql, args);
        }
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize seed JSON", ex);
        }
    }

    private String productSnapshotJson(SeedPlan.SeedProduct product) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("spu_code", product.spuCode());
        snapshot.put("category_key", product.categoryKey());
        snapshot.put("title", product.title());
        snapshot.put("brand", product.brand());
        snapshot.put("description", product.description());
        snapshot.put("selling_points", product.sellingPoints());
        snapshot.put("images", product.images());
        snapshot.put("status", product.status());
        snapshot.put("compliance_status", product.complianceStatus());
        snapshot.put("risk_level", product.riskLevel());
        List<Map<String, Object>> skus = new ArrayList<>();
        for (SeedPlan.SeedSku sku : product.skus()) {
            Map<String, Object> skuMap = new LinkedHashMap<>();
            skuMap.put("sku_code", sku.skuCode());
            skuMap.put("spec", sku.spec());
            skuMap.put("price_cents", sku.priceCents());
            skuMap.put("cost_cents", sku.costCents());
            skuMap.put("status", sku.status());
            skus.add(skuMap);
        }
        snapshot.put("skus", skus);
        Map<String, Object> seedMeta = new LinkedHashMap<>();
        seedMeta.put("seed_source", product.templateSource());
        seedMeta.put("seed_version", product.seedVersion());
        seedMeta.put("template_key", product.templateKey());
        seedMeta.put("template_source", product.templateSource());
        snapshot.put("seed_meta", seedMeta);
        return json(snapshot);
    }

    private static Map<String, Object> inventoryState(long onHand, long reserved, long locked) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("on_hand", onHand);
        state.put("reserved", reserved);
        state.put("locked", locked);
        return state;
    }

    private static SeedPlan.SeedInventory findInventory(SeedPlan plan, String skuCode) {
        for (SeedPlan.SeedInventory item : plan.inventories()) {
            if (item.skuCode().equals(skuCode)) {
                return item;
            }
        }
        throw new IllegalStateException("Missing generated inventory for SKU " + skuCode);
    }

    private static SeedPlan.SeedInventoryLog findInventoryLog(SeedPlan plan, String skuCode) {
        for (SeedPlan.SeedInventoryLog item : plan.inventoryLogs()) {
            if (item.skuCode().equals(skuCode)) {
                return item;
            }
        }
        throw new IllegalStateException("Missing generated inventory log for SKU " + skuCode);
    }

    private static SeedPlan.SeedInventoryPolicy findPolicy(SeedPlan plan, String skuCode) {
        for (SeedPlan.SeedInventoryPolicy item : plan.inventoryPolicies()) {
            if (item.skuCode().equals(skuCode)) {
                return item;
            }
        }
        throw new IllegalStateException("Missing generated inventory policy for SKU " + skuCode);
    }

    private static String requireId(Map<String, String> ids, String key, String label) {
        String id = ids.get(key);
        if (id == null) {
            throw new IllegalStateException("Unresolved " + label + ": " + key);
        }
        return id;
    }

    private Map<String, UserRow> loadUsers() {
        Map<String, UserRow> map = new HashMap<>();
        jdbcTemplate.query("SELECT id, username, platform_role, deleted_at FROM users", rs -> {
            map.put(rs.getString("username"), new UserRow(
                    rs.getString("id"), rs.getString("platform_role"), timestampOrNull(rs.getTimestamp("deleted_at"))));
        });
        return map;
    }

    private Map<String, StoreRow> loadStores() {
        Map<String, StoreRow> map = new HashMap<>();
        jdbcTemplate.query("SELECT id, name, store_type, deleted_at FROM stores", rs -> {
            map.put(rs.getString("name"), new StoreRow(
                    rs.getString("id"), rs.getString("store_type"),
                    timestampOrNull(rs.getTimestamp("deleted_at"))));
        });
        return map;
    }

    private Map<String, MemberRow> loadMembers() {
        Map<String, MemberRow> map = new HashMap<>();
        jdbcTemplate.query("SELECT id, store_id, user_id, role FROM store_members", rs -> {
            map.put(rs.getString("store_id") + "|" + rs.getString("user_id"),
                    new MemberRow(rs.getString("id"), rs.getString("role")));
        });
        return map;
    }

    private Map<String, CategoryRow> loadCategories() {
        Map<String, CategoryRow> map = new HashMap<>();
        jdbcTemplate.query("SELECT id, name, parent_id FROM categories", rs -> {
            String parentId = rs.getString("parent_id");
            String key = rs.getString("name") + "|" + (parentId == null ? "ROOT" : parentId);
            map.put(key, new CategoryRow(rs.getString("id")));
        });
        return map;
    }

    private Map<String, ProductRow> loadProducts() {
        Map<String, ProductRow> map = new HashMap<>();
        jdbcTemplate.query("SELECT id, store_id, spu_code FROM products", rs -> {
            String key = rs.getString("store_id") + "|" + rs.getString("spu_code");
            map.put(key, new ProductRow(rs.getString("id"), rs.getString("store_id"), rs.getString("spu_code")));
        });
        return map;
    }

    private Map<String, SkuRow> loadSkus() {
        Map<String, SkuRow> map = new HashMap<>();
        jdbcTemplate.query("SELECT id, store_id, sku_code, product_id FROM product_skus", rs -> {
            String key = rs.getString("store_id") + "|" + rs.getString("sku_code");
            map.put(key, new SkuRow(rs.getString("id"), rs.getString("product_id")));
        });
        return map;
    }

    private Set<String> loadProductVersions() {
        Set<String> set = new HashSet<>();
        jdbcTemplate.query("SELECT product_id, version_no FROM product_versions", rs -> {
            set.add(rs.getString("product_id") + "|" + rs.getInt("version_no"));
        });
        return set;
    }

    private Set<String> loadInventorySkuIds() {
        Set<String> set = new HashSet<>();
        jdbcTemplate.query("SELECT sku_id FROM inventory", rs -> {
            set.add(rs.getString("sku_id"));
        });
        return set;
    }

    private Set<String> loadSeedLogSkuIds() {
        Set<String> set = new HashSet<>();
        jdbcTemplate.query("SELECT DISTINCT sku_id FROM inventory_logs "
                + "WHERE change_type = 'SEED_INIT' AND biz_type = 'SEED_INIT' AND source = 'SEED'",
                rs -> {
                    set.add(rs.getString("sku_id"));
                });
        return set;
    }

    private Set<String> loadInventoryPolicyKeys() {
        Set<String> set = new HashSet<>();
        jdbcTemplate.query("SELECT store_id, sku_id FROM inventory_policies", rs -> {
            set.add(rs.getString("store_id") + "|" + rs.getString("sku_id"));
        });
        return set;
    }

    private Set<String> loadStoreConfigKeys() {
        Set<String> set = new HashSet<>();
        jdbcTemplate.query("SELECT store_id, config_type FROM store_configs", rs -> {
            set.add(rs.getString("store_id") + "|" + rs.getString("config_type"));
        });
        return set;
    }

    private static Timestamp timestampOrNull(Timestamp value) {
        return value;
    }

    private record UserRow(String id, String platformRole, Timestamp deletedAt) {
    }

    private record StoreRow(String id, String storeType, Timestamp deletedAt) {
    }

    private record MemberRow(String id, String role) {
    }

    private record CategoryRow(String id) {
    }

    private record ProductRow(String id, String storeId, String spuCode) {
    }

    private record SkuRow(String id, String productId) {
    }
}
