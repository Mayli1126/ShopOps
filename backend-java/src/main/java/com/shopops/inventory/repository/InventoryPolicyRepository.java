package com.shopops.inventory.repository;

import com.shopops.inventory.repository.InventoryRows.PolicyRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class InventoryPolicyRepository {
    private static final String COLUMNS =
            "id, store_id, sku_id, safety_stock, lead_time_days, safety_cover_days, "
                    + "near_stockout_days, slow_moving_days, slow_moving_min_available, version, "
                    + "created_at, updated_at";
    private static final RowMapper<PolicyRow> MAPPER = (rs, rowNum) -> new PolicyRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("sku_id"),
            rs.getInt("safety_stock"),
            rs.getInt("lead_time_days"),
            rs.getInt("safety_cover_days"),
            rs.getInt("near_stockout_days"),
            rs.getInt("slow_moving_days"),
            rs.getInt("slow_moving_min_available"),
            rs.getLong("version"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public InventoryPolicyRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<PolicyRow> findByStoreSku(String storeId, String skuId) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM inventory_policies WHERE store_id = ? AND sku_id = ?",
                MAPPER, storeId, skuId).stream().findFirst();
    }

    public Optional<PolicyRow> findByStoreSkuForUpdate(String storeId, String skuId) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM inventory_policies WHERE store_id = ? AND sku_id = ? "
                        + "FOR UPDATE", MAPPER, storeId, skuId).stream().findFirst();
    }

    public long count(String storeId, String skuId) {
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        String where = "store_id = ?";
        if (skuId != null) {
            where += " AND sku_id = ?";
            args.add(skuId);
        }
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory_policies WHERE " + where, Long.class, args.toArray());
        return count == null ? 0L : count;
    }

    public List<PolicyRow> list(String storeId, String skuId, int limit, long offset) {
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        String where = "store_id = ?";
        if (skuId != null) {
            where += " AND sku_id = ?";
            args.add(skuId);
        }
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM inventory_policies WHERE " + where
                        + " ORDER BY created_at ASC, id ASC LIMIT ? OFFSET ?",
                MAPPER, args.toArray());
    }

    public void insert(String id, String storeId, String skuId, int safetyStock, int leadTimeDays,
                       int safetyCoverDays, int nearStockoutDays, int slowMovingDays,
                       int slowMovingMinAvailable, LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO inventory_policies (id, store_id, sku_id, safety_stock, lead_time_days, "
                        + "safety_cover_days, near_stockout_days, slow_moving_days, "
                        + "slow_moving_min_available, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)",
                id, storeId, skuId, safetyStock, leadTimeDays, safetyCoverDays, nearStockoutDays,
                slowMovingDays, slowMovingMinAvailable, ts, ts);
    }

    public int update(String id, long expectedVersion, int safetyStock, int leadTimeDays,
                      int safetyCoverDays, int nearStockoutDays, int slowMovingDays,
                      int slowMovingMinAvailable, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE inventory_policies SET safety_stock = ?, lead_time_days = ?, "
                        + "safety_cover_days = ?, near_stockout_days = ?, slow_moving_days = ?, "
                        + "slow_moving_min_available = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ?",
                safetyStock, leadTimeDays, safetyCoverDays, nearStockoutDays, slowMovingDays,
                slowMovingMinAvailable, Timestamp.valueOf(now), id, expectedVersion);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
