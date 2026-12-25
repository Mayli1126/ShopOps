package com.shopops.catalog.repository;

import com.shopops.catalog.repository.CatalogRows.MallProductLookup;
import com.shopops.catalog.repository.CatalogRows.MallProductRow;
import com.shopops.catalog.repository.CatalogRows.MallSkuRow;
import com.shopops.catalog.repository.CatalogRows.MallStoreRow;
import com.shopops.catalog.support.CatalogQuerySupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class MallCatalogRepository {
    private static final String MIN_PRICE_SUBQUERY =
            "(SELECT MIN(ps.price_cents) FROM product_skus ps "
                    + "WHERE ps.product_id = p.id AND ps.store_id = p.store_id "
                    + "AND ps.status = 'ACTIVE' AND ps.deleted_at IS NULL)";

    private final JdbcTemplate jdbcTemplate;

    public MallCatalogRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public long countBrowsableStores() {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM stores WHERE status = 'ACTIVE' AND deleted_at IS NULL "
                        + "AND store_type IN ('DEMO','REAL')", Long.class);
        return count == null ? 0L : count;
    }

    public List<MallStoreRow> listBrowsableStores(int limit, long offset) {
        return jdbcTemplate.query(
                "SELECT id, name, timezone, status, store_type, created_at, updated_at FROM stores "
                        + "WHERE status = 'ACTIVE' AND deleted_at IS NULL "
                        + "AND store_type IN ('DEMO','REAL') "
                        + "ORDER BY created_at DESC, id ASC LIMIT ? OFFSET ?",
                (rs, rowNum) -> new MallStoreRow(
                        rs.getString("id"),
                        rs.getString("name"),
                        rs.getString("timezone"),
                        rs.getString("status"),
                        rs.getString("store_type"),
                        toLocal(rs.getTimestamp("created_at")),
                        toLocal(rs.getTimestamp("updated_at"))),
                limit, offset);
    }

    public long countMallProducts(String storeId, List<String> categoryIds, String keyword) {
        Filter filter = buildFilter(storeId, categoryIds, keyword);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM products p JOIN stores st ON st.id = p.store_id WHERE "
                        + filter.where(), Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    public List<MallProductRow> listMallProducts(String storeId, List<String> categoryIds,
                                                 String keyword, String sort, int limit, long offset) {
        Filter filter = buildFilter(storeId, categoryIds, keyword);
        String orderBy = "created_at".equals(sort)
                ? "ORDER BY p.created_at ASC, p.id ASC"
                : "ORDER BY p.created_at DESC, p.id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT p.id, p.store_id, p.category_id, p.title, p.brand, p.description, "
                        + "p.selling_points_json, p.images_json, p.status, "
                        + MIN_PRICE_SUBQUERY + " AS min_price_cents, p.created_at, p.updated_at "
                        + "FROM products p JOIN stores st ON st.id = p.store_id WHERE "
                        + filter.where() + " " + orderBy + " LIMIT ? OFFSET ?",
                (rs, rowNum) -> new MallProductRow(
                        rs.getString("id"),
                        rs.getString("store_id"),
                        rs.getString("category_id"),
                        rs.getString("title"),
                        rs.getString("brand"),
                        rs.getString("description"),
                        rs.getString("selling_points_json"),
                        rs.getString("images_json"),
                        rs.getString("status"),
                        nullableLong(rs.getObject("min_price_cents")),
                        toLocal(rs.getTimestamp("created_at")),
                        toLocal(rs.getTimestamp("updated_at"))),
                args.toArray());
    }

    public Optional<MallProductLookup> findProductForMall(String productId) {
        return jdbcTemplate.query(
                        "SELECT p.id, p.store_id, p.category_id, p.title, p.brand, p.description, "
                                + "p.selling_points_json, p.images_json, p.status, p.deleted_at, "
                                + "p.created_at, p.updated_at, st.status AS store_status, "
                                + "st.deleted_at AS store_deleted_at, st.store_type "
                                + "FROM products p JOIN stores st ON st.id = p.store_id WHERE p.id = ?",
                        (rs, rowNum) -> new MallProductLookup(
                                rs.getString("id"),
                                rs.getString("store_id"),
                                rs.getString("category_id"),
                                rs.getString("title"),
                                rs.getString("brand"),
                                rs.getString("description"),
                                rs.getString("selling_points_json"),
                                rs.getString("images_json"),
                                rs.getString("status"),
                                toLocal(rs.getTimestamp("deleted_at")),
                                toLocal(rs.getTimestamp("created_at")),
                                toLocal(rs.getTimestamp("updated_at")),
                                rs.getString("store_status"),
                                toLocal(rs.getTimestamp("store_deleted_at")),
                                rs.getString("store_type")),
                        productId)
                .stream().findFirst();
    }

    public List<MallSkuRow> listMallSkus(String storeId, String productId) {
        return jdbcTemplate.query(
                "SELECT s.id, s.product_id, s.sku_code, s.spec_json, s.price_cents, s.status, "
                        + "i.on_hand, i.reserved, i.locked "
                        + "FROM product_skus s LEFT JOIN inventory i "
                        + "ON i.sku_id = s.id AND i.store_id = s.store_id "
                        + "WHERE s.store_id = ? AND s.product_id = ? AND s.status = 'ACTIVE' "
                        + "AND s.deleted_at IS NULL ORDER BY s.price_cents ASC, s.id ASC",
                (rs, rowNum) -> new MallSkuRow(
                        rs.getString("id"),
                        rs.getString("product_id"),
                        rs.getString("sku_code"),
                        rs.getString("spec_json"),
                        rs.getLong("price_cents"),
                        rs.getString("status"),
                        nullableLong(rs.getObject("on_hand")),
                        nullableLong(rs.getObject("reserved")),
                        nullableLong(rs.getObject("locked"))),
                storeId, productId);
    }

    private static Filter buildFilter(String storeId, List<String> categoryIds, String keyword) {
        StringBuilder where = new StringBuilder(
                "p.status = 'ONLINE' AND p.deleted_at IS NULL "
                        + "AND st.status = 'ACTIVE' AND st.deleted_at IS NULL "
                        + "AND st.store_type IN ('DEMO','REAL')");
        List<Object> args = new ArrayList<>();
        if (storeId != null) {
            where.append(" AND p.store_id = ?");
            args.add(storeId);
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
                    + "OR p.description LIKE ? ESCAPE '!')");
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
