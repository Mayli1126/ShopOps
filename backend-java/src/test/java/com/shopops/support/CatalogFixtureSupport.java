package com.shopops.support;

import com.shopops.common.id.UuidV7;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** Deterministic T07 catalog fixture writer; tracks created IDs for cleanup in tests. */
public class CatalogFixtureSupport {
    private final JdbcTemplate jdbcTemplate;
    private final List<String> productIds = new ArrayList<>();
    private final List<String> skuIds = new ArrayList<>();
    private final List<String> categoryIds = new ArrayList<>();
    private final List<String> storeIds = new ArrayList<>();
    private final List<String> versionIds = new ArrayList<>();
    private final List<String> complianceIds = new ArrayList<>();

    public CatalogFixtureSupport(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public String createStore(String id, String name, String storeType, String status,
                              LocalDateTime deletedAt, LocalDateTime createdAt) {
        jdbcTemplate.update(
                "INSERT INTO stores (id, owner_id, name, timezone, status, store_type, deleted_at, "
                        + "created_at, updated_at) VALUES (?, ?, ?, 'Asia/Shanghai', ?, ?, ?, ?, ?)",
                id, UuidV7.nextString(), name, status, storeType,
                deletedAt == null ? null : Timestamp.valueOf(deletedAt),
                Timestamp.valueOf(createdAt), Timestamp.valueOf(createdAt));
        storeIds.add(id);
        return id;
    }

    public String createCategory(String id, String name, String parentId, int sortNo, String status) {
        jdbcTemplate.update(
                "INSERT INTO categories (id, name, parent_id, status, sort_no, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                id, name, parentId, status, sortNo,
                Timestamp.valueOf(LocalDateTime.now()), Timestamp.valueOf(LocalDateTime.now()));
        categoryIds.add(id);
        return id;
    }

    public String createProduct(String id, String storeId, String categoryId, String spuCode,
                                String title, String brand, String description, String status,
                                LocalDateTime deletedAt, LocalDateTime createdAt) {
        String sellingPoints = "[\"卖点1\",\"卖点2\"]";
        String images = "[\"/seed/placeholders/beauty_skincare.svg\"]";
        jdbcTemplate.update(
                "INSERT INTO products (id, store_id, spu_code, category_id, title, brand, description, "
                        + "selling_points_json, images_json, status, current_version_no, compliance_status, "
                        + "risk_level, created_by, updated_by, version, deleted_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, 'PASS', 'NONE', NULL, NULL, 0, ?, ?, ?)",
                id, storeId, spuCode, categoryId, title, brand, description, sellingPoints, images,
                status, deletedAt == null ? null : Timestamp.valueOf(deletedAt),
                Timestamp.valueOf(createdAt), Timestamp.valueOf(createdAt));
        productIds.add(id);
        return id;
    }

    public String createSku(String id, String storeId, String productId, String skuCode,
                            String specJson, long priceCents, long costCents, String status,
                            LocalDateTime createdAt) {
        jdbcTemplate.update(
                "INSERT INTO product_skus (id, store_id, product_id, sku_code, spec_json, price_cents, "
                        + "cost_cents, status, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)",
                id, storeId, productId, skuCode, specJson, priceCents, costCents, status,
                Timestamp.valueOf(createdAt), Timestamp.valueOf(createdAt));
        skuIds.add(id);
        return id;
    }

    public String createInventory(String skuId, String storeId, long onHand, long reserved, long locked) {
        String id = UuidV7.nextString();
        jdbcTemplate.update(
                "INSERT INTO inventory (id, store_id, sku_id, on_hand, reserved, locked, version, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, 0, ?, ?)",
                id, storeId, skuId, onHand, reserved, locked,
                Timestamp.valueOf(LocalDateTime.now()), Timestamp.valueOf(LocalDateTime.now()));
        return id;
    }

    public String createVersion(String id, String storeId, String productId, int versionNo,
                                String snapshotJson, String complianceJson, String operatorId,
                                String source, LocalDateTime createdAt) {
        jdbcTemplate.update(
                "INSERT INTO product_versions (id, store_id, product_id, version_no, snapshot_json, "
                        + "compliance_json, operator_id, source, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, storeId, productId, versionNo, snapshotJson, complianceJson, operatorId, source,
                Timestamp.valueOf(createdAt), Timestamp.valueOf(createdAt));
        versionIds.add(id);
        return id;
    }

    public String createComplianceCheck(String id, String storeId, String productId, int versionNo,
                                        String status, String issuesJson, String checkerVersion,
                                        LocalDateTime checkedAt) {
        jdbcTemplate.update(
                "INSERT INTO product_compliance_checks (id, store_id, product_id, version_no, status, "
                        + "issues_json, checker_version, checked_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, storeId, productId, versionNo, status, issuesJson, checkerVersion,
                Timestamp.valueOf(checkedAt), Timestamp.valueOf(checkedAt), Timestamp.valueOf(checkedAt));
        complianceIds.add(id);
        return id;
    }

    public void cleanup() {
        for (String id : complianceIds) {
            jdbcTemplate.update("DELETE FROM product_compliance_checks WHERE id = ?", id);
        }
        for (String id : versionIds) {
            jdbcTemplate.update("DELETE FROM product_versions WHERE id = ?", id);
        }
        for (String skuId : skuIds) {
            jdbcTemplate.update("DELETE FROM inventory WHERE sku_id = ?", skuId);
            jdbcTemplate.update("DELETE FROM product_skus WHERE id = ?", skuId);
        }
        for (String productId : productIds) {
            jdbcTemplate.update("DELETE FROM product_skus WHERE product_id = ?", productId);
            jdbcTemplate.update("DELETE FROM products WHERE id = ?", productId);
        }
        for (String categoryId : categoryIds) {
            jdbcTemplate.update("DELETE FROM categories WHERE id = ?", categoryId);
        }
        for (String storeId : storeIds) {
            jdbcTemplate.update("DELETE FROM store_members WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM stores WHERE id = ?", storeId);
        }
        productIds.clear();
        skuIds.clear();
        categoryIds.clear();
        storeIds.clear();
        versionIds.clear();
        complianceIds.clear();
    }
}
