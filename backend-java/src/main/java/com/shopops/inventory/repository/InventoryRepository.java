package com.shopops.inventory.repository;

import com.shopops.inventory.repository.InventoryRows.InventoryRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class InventoryRepository {
    private static final String SELECT_BASE =
            "SELECT i.id, i.store_id, i.sku_id, i.on_hand, i.reserved, i.locked, i.version, "
                    + "i.created_at, i.updated_at, s.sku_code, s.product_id, p.title AS product_title, "
                    + "s.spec_json, s.status AS sku_status, s.deleted_at AS sku_deleted_at "
                    + "FROM inventory i LEFT JOIN product_skus s ON s.id = i.sku_id AND s.store_id = i.store_id "
                    + "LEFT JOIN products p ON p.id = s.product_id AND p.store_id = i.store_id ";
    private static final String RAW_COLUMNS =
            "id, store_id, sku_id, on_hand, reserved, locked, version, created_at, updated_at";
    private static final RowMapper<InventoryRow> JOINED_MAPPER = (rs, rowNum) -> new InventoryRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("sku_id"),
            rs.getLong("on_hand"),
            rs.getLong("reserved"),
            rs.getLong("locked"),
            rs.getLong("version"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")),
            rs.getString("sku_code"),
            rs.getString("product_id"),
            rs.getString("product_title"),
            rs.getString("spec_json"),
            rs.getString("sku_status"),
            local(rs.getTimestamp("sku_deleted_at")));
    private static final RowMapper<InventoryRow> RAW_MAPPER = (rs, rowNum) -> new InventoryRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("sku_id"),
            rs.getLong("on_hand"),
            rs.getLong("reserved"),
            rs.getLong("locked"),
            rs.getLong("version"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")),
            null, null, null, null, null, null);

    private final JdbcTemplate jdbcTemplate;

    public InventoryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public long countInventory(String storeId, String skuId, String alertType) {
        Filter filter = buildFilter(storeId, skuId, alertType);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory i WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    public List<InventoryRow> listInventory(String storeId, String skuId, String alertType,
                                            String sort, int limit, long offset) {
        Filter filter = buildFilter(storeId, skuId, alertType);
        String orderBy = switch (sort == null ? "-created_at" : sort) {
            case "created_at" -> "ORDER BY i.created_at ASC, i.id ASC";
            case "available" -> "ORDER BY (i.on_hand - i.reserved - i.locked) ASC, i.id ASC";
            case "-available" -> "ORDER BY (i.on_hand - i.reserved - i.locked) DESC, i.id ASC";
            case "on_hand" -> "ORDER BY i.on_hand ASC, i.id ASC";
            case "-on_hand" -> "ORDER BY i.on_hand DESC, i.id ASC";
            default -> "ORDER BY i.created_at DESC, i.id ASC";
        };
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(SELECT_BASE + "WHERE " + filter.where() + " " + orderBy
                + " LIMIT ? OFFSET ?", JOINED_MAPPER, args.toArray());
    }

    public List<InventoryRow> listAllInventory(String storeId) {
        return jdbcTemplate.query(SELECT_BASE + "WHERE i.store_id = ? ORDER BY i.sku_id ASC",
                JOINED_MAPPER, storeId);
    }

    public Optional<InventoryRow> findBySku(String storeId, String skuId) {
        return jdbcTemplate.query(SELECT_BASE + "WHERE i.store_id = ? AND i.sku_id = ?",
                JOINED_MAPPER, storeId, skuId).stream().findFirst();
    }

    public Optional<InventoryRow> findAnyBySku(String skuId) {
        return jdbcTemplate.query(SELECT_BASE + "WHERE i.sku_id = ?", JOINED_MAPPER, skuId)
                .stream().findFirst();
    }

    public Optional<String> findLatestLogAfterJson(String storeId, String skuId) {
        return jdbcTemplate.query(
                        "SELECT after_json FROM inventory_logs WHERE store_id = ? AND sku_id = ? "
                                + "ORDER BY created_at DESC, id DESC LIMIT 1",
                        (rs, rowNum) -> rs.getString("after_json"), storeId, skuId)
                .stream().findFirst();
    }

    public void insertLog(String id, String storeId, String skuId, String changeType,
                          long deltaOnHand, long deltaReserved, long deltaLocked,
                          String beforeJson, String afterJson, String bizType, String bizId,
                          String operatorId, String source, String traceId, LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO inventory_logs (id, store_id, sku_id, change_type, delta_on_hand, "
                        + "delta_reserved, delta_locked, before_json, after_json, biz_type, biz_id, "
                        + "operator_id, source, trace_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, storeId, skuId, changeType, deltaOnHand, deltaReserved, deltaLocked,
                beforeJson, afterJson, bizType, bizId, operatorId, source, traceId, ts, ts);
    }

    public Optional<InventoryRow> findById(String id) {
        return jdbcTemplate.query(SELECT_BASE + "WHERE i.id = ?", JOINED_MAPPER, id)
                .stream().findFirst();
    }

    public Optional<InventoryRow> findBySkuForUpdate(String storeId, String skuId) {
        return jdbcTemplate.query("SELECT " + RAW_COLUMNS + " FROM inventory "
                        + "WHERE store_id = ? AND sku_id = ? FOR UPDATE",
                RAW_MAPPER, storeId, skuId).stream().findFirst();
    }

    public Optional<InventoryRow> findByIdForUpdate(String id) {
        return jdbcTemplate.query("SELECT " + RAW_COLUMNS + " FROM inventory WHERE id = ? FOR UPDATE",
                RAW_MAPPER, id).stream().findFirst();
    }

    public void ensureInventory(String storeId, String skuId, LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO inventory (id, store_id, sku_id, on_hand, reserved, locked, version, "
                        + "created_at, updated_at) VALUES (?, ?, ?, 0, 0, 0, 0, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE updated_at = updated_at",
                com.shopops.common.id.UuidV7.nextString(), storeId, skuId, ts, ts);
    }

    public int changeOnHand(String id, long expectedVersion, long delta, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE inventory SET on_hand = on_hand + ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ? AND on_hand + ? >= 0 "
                        + "AND on_hand + ? - reserved - locked >= 0",
                delta, Timestamp.valueOf(now), id, expectedVersion, delta, delta);
    }

    private static Filter buildFilter(String storeId, String skuId, String alertType) {
        StringBuilder where = new StringBuilder("i.store_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        if (skuId != null) {
            where.append(" AND i.sku_id = ?");
            args.add(skuId);
        }
        if (alertType != null) {
            where.append(" AND EXISTS (SELECT 1 FROM inventory_alerts a WHERE a.store_id = i.store_id "
                    + "AND a.sku_id = i.sku_id AND a.alert_type = ? "
                    + "AND a.status IN ('OPEN','ACKNOWLEDGED'))");
            args.add(alertType);
        }
        return new Filter(where.toString(), args);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private record Filter(String where, List<Object> args) {
    }
}
