package com.shopops.catalog.repository;

import com.shopops.catalog.repository.CatalogRows.ComplianceCheckRow;
import com.shopops.catalog.repository.CatalogRows.OpsProductRow;
import com.shopops.catalog.repository.CatalogRows.OpsSkuRow;
import com.shopops.catalog.repository.CatalogRows.ProductVersionRow;
import com.shopops.catalog.support.CatalogQuerySupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class OpsProductRepository {
    private static final String MIN_PRICE_SUBQUERY =
            "(SELECT MIN(ps.price_cents) FROM product_skus ps "
                    + "WHERE ps.product_id = p.id AND ps.store_id = p.store_id "
                    + "AND ps.status = 'ACTIVE' AND ps.deleted_at IS NULL)";

    private final JdbcTemplate jdbcTemplate;

    public OpsProductRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public long countOpsProducts(String storeId, String status, List<String> categoryIds,
                                 String keyword) {
        Filter filter = buildFilter(storeId, status, categoryIds, keyword);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM products p WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    public List<OpsProductRow> listOpsProducts(String storeId, String status, List<String> categoryIds,
                                               String keyword, String sort, int limit, long offset) {
        Filter filter = buildFilter(storeId, status, categoryIds, keyword);
        String orderBy = "created_at".equals(sort)
                ? "ORDER BY p.created_at ASC, p.id ASC"
                : "ORDER BY p.created_at DESC, p.id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT p.id, p.store_id, p.spu_code, p.category_id, p.title, p.brand, p.description, "
                        + "p.selling_points_json, p.images_json, p.status, p.current_version_no, "
                        + "p.compliance_status, p.risk_level, p.version, "
                        + MIN_PRICE_SUBQUERY + " AS min_price_cents, p.deleted_at, "
                        + "p.created_at, p.updated_at FROM products p WHERE "
                        + filter.where() + " " + orderBy + " LIMIT ? OFFSET ?",
                (rs, rowNum) -> mapProduct(rs),
                args.toArray());
    }

    public Optional<OpsProductRow> findProductById(String productId) {
        return jdbcTemplate.query(
                        "SELECT p.id, p.store_id, p.spu_code, p.category_id, p.title, p.brand, "
                                + "p.description, p.selling_points_json, p.images_json, p.status, "
                                + "p.current_version_no, p.compliance_status, p.risk_level, p.version, "
                                + "NULL AS min_price_cents, p.deleted_at, p.created_at, p.updated_at "
                                + "FROM products p WHERE p.id = ?",
                        (rs, rowNum) -> mapProduct(rs), productId)
                .stream().findFirst();
    }

    public List<OpsSkuRow> listOpsSkus(String storeId, String productId) {
        return jdbcTemplate.query(
                "SELECT s.id, s.store_id, s.product_id, s.sku_code, s.spec_json, s.price_cents, "
                        + "s.cost_cents, s.status, s.version, i.on_hand, i.reserved, i.locked "
                        + "FROM product_skus s LEFT JOIN inventory i "
                        + "ON i.sku_id = s.id AND i.store_id = s.store_id "
                        + "WHERE s.store_id = ? AND s.product_id = ? AND s.deleted_at IS NULL "
                        + "ORDER BY s.sku_code ASC, s.id ASC",
                (rs, rowNum) -> new OpsSkuRow(
                        rs.getString("id"),
                        rs.getString("store_id"),
                        rs.getString("product_id"),
                        rs.getString("sku_code"),
                        rs.getString("spec_json"),
                        rs.getLong("price_cents"),
                        rs.getLong("cost_cents"),
                        rs.getString("status"),
                        rs.getLong("version"),
                        nullableLong(rs.getObject("on_hand")),
                        nullableLong(rs.getObject("reserved")),
                        nullableLong(rs.getObject("locked"))),
                storeId, productId);
    }

    public Optional<ComplianceCheckRow> findLatestCompliance(String storeId, String productId,
                                                             int versionNo) {
        return jdbcTemplate.query(
                        "SELECT id, store_id, product_id, version_no, status, issues_json, "
                                + "checker_version, checked_at FROM product_compliance_checks "
                                + "WHERE store_id = ? AND product_id = ? AND version_no = ? "
                                + "ORDER BY checked_at DESC, id DESC LIMIT 1",
                        (rs, rowNum) -> new ComplianceCheckRow(
                                rs.getString("id"),
                                rs.getString("store_id"),
                                rs.getString("product_id"),
                                rs.getInt("version_no"),
                                rs.getString("status"),
                                rs.getString("issues_json"),
                                rs.getString("checker_version"),
                                toLocal(rs.getTimestamp("checked_at"))),
                        storeId, productId, versionNo)
                .stream().findFirst();
    }

    public long countVersions(String storeId, String productId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_versions WHERE store_id = ? AND product_id = ?",
                Long.class, storeId, productId);
        return count == null ? 0L : count;
    }

    public List<ProductVersionRow> listVersions(String storeId, String productId, int limit,
                                                long offset) {
        return jdbcTemplate.query(
                "SELECT id, product_id, version_no, snapshot_json, compliance_json, operator_id, "
                        + "source, created_at FROM product_versions "
                        + "WHERE store_id = ? AND product_id = ? "
                        + "ORDER BY version_no DESC, id ASC LIMIT ? OFFSET ?",
                (rs, rowNum) -> new ProductVersionRow(
                        rs.getString("id"),
                        rs.getString("product_id"),
                        rs.getInt("version_no"),
                        rs.getString("snapshot_json"),
                        rs.getString("compliance_json"),
                        rs.getString("operator_id"),
                        rs.getString("source"),
                        toLocal(rs.getTimestamp("created_at"))),
                storeId, productId, limit, offset);
    }

    private static OpsProductRow mapProduct(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new OpsProductRow(
                rs.getString("id"),
                rs.getString("store_id"),
                rs.getString("spu_code"),
                rs.getString("category_id"),
                rs.getString("title"),
                rs.getString("brand"),
                rs.getString("description"),
                rs.getString("selling_points_json"),
                rs.getString("images_json"),
                rs.getString("status"),
                rs.getInt("current_version_no"),
                rs.getString("compliance_status"),
                rs.getString("risk_level"),
                rs.getLong("version"),
                nullableLong(rs.getObject("min_price_cents")),
                toLocal(rs.getTimestamp("deleted_at")),
                toLocal(rs.getTimestamp("created_at")),
                toLocal(rs.getTimestamp("updated_at")));
    }

    private static Filter buildFilter(String storeId, String status, List<String> categoryIds,
                                      String keyword) {
        StringBuilder where = new StringBuilder(
                "p.store_id = ? AND p.deleted_at IS NULL AND p.status <> 'DELETED'");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        if (status != null) {
            where.append(" AND p.status = ?");
            args.add(status);
        }
        if (categoryIds != null) {
            if (categoryIds.isEmpty()) {
                where.append(" AND 1 = 0");
            } else {
                where.append(" AND p.category_id IN (")
                        .append(String.join(",", categoryIds.stream().map(id -> "?").toList()))
                        .append(")");
                args.addAll(categoryIds);
            }
        }
        if (keyword != null) {
            String pattern = "%" + CatalogQuerySupport.escapeLike(keyword) + "%";
            where.append(" AND (p.title LIKE ? ESCAPE '!' OR p.brand LIKE ? ESCAPE '!' "
                    + "OR p.description LIKE ? ESCAPE '!' OR p.spu_code LIKE ? ESCAPE '!')");
            args.add(pattern);
            args.add(pattern);
            args.add(pattern);
            args.add(pattern);
        }
        return new Filter(where.toString(), args);
    }

    private static Long nullableLong(Object value) {
        if (value == null) {
            return null;
        }
        return ((Number) value).longValue();
    }

    private static LocalDateTime toLocal(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    private record Filter(String where, List<Object> args) {
    }
}
