package com.shopops.aftersales.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** Persistence for approval-driven reshipments (created only by RESHIP_ORDER phase 1). */
@Repository
public class ReshipmentRepository {
    private final JdbcTemplate jdbcTemplate;

    public ReshipmentRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    private static final RowMapper<ReshipmentRow> MAPPER = (rs, rowNum) -> new ReshipmentRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("order_id"),
            rs.getString("anomaly_id"),
            rs.getString("status"),
            rs.getString("approval_id"),
            rs.getString("created_by"),
            rs.getLong("version"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    public Optional<ReshipmentRow> findByApprovalId(String approvalId) {
        return jdbcTemplate.query(
                "SELECT id, store_id, order_id, anomaly_id, status, approval_id, created_by, "
                        + "version, created_at, updated_at FROM reshipments WHERE approval_id = ?",
                MAPPER, approvalId).stream().findFirst();
    }

    public List<ReshipmentItemRow> listItems(String reshipmentId) {
        return jdbcTemplate.query(
                "SELECT id, store_id, reshipment_id, order_item_id, sku_id, quantity, "
                        + "created_at, updated_at FROM reshipment_items WHERE reshipment_id = ? "
                        + "ORDER BY id ASC",
                (rs, rowNum) -> new ReshipmentItemRow(
                        rs.getString("id"), rs.getString("store_id"),
                        rs.getString("reshipment_id"), rs.getString("order_item_id"),
                        rs.getString("sku_id"), rs.getInt("quantity"),
                        local(rs.getTimestamp("created_at")),
                        local(rs.getTimestamp("updated_at"))),
                reshipmentId);
    }

    public int sumActiveReshipQuantity(String orderItemId) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(ri.quantity), 0) FROM reshipment_items ri "
                        + "JOIN reshipments r ON r.id = ri.reshipment_id "
                        + "WHERE ri.order_item_id = ? AND r.status <> 'CANCELLED'",
                Integer.class, orderItemId);
        return value == null ? 0 : value;
    }

    public void insertReshipment(String id, String storeId, String orderId, String anomalyId,
                                 String approvalId, String createdBy, LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO reshipments (id, store_id, order_id, anomaly_id, status, approval_id, "
                        + "created_by, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 'CREATED', ?, ?, 0, ?, ?)",
                id, storeId, orderId, anomalyId, approvalId, createdBy, ts, ts);
    }

    public void insertItem(String id, String storeId, String reshipmentId, String orderItemId,
                           String skuId, int quantity, LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO reshipment_items (id, store_id, reshipment_id, order_item_id, sku_id, "
                        + "quantity, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                id, storeId, reshipmentId, orderItemId, skuId, quantity, ts, ts);
    }

    public void insertLogistics(String id, String storeId, String orderId, String reshipmentId,
                                String trackingNo, String carrier, String status,
                                LocalDateTime shippedAt, LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO logistics (id, store_id, order_id, shipment_type, reshipment_id, "
                        + "tracking_no, carrier, status, shipped_at, delivered_at, version, "
                        + "created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'RESHIP', ?, ?, ?, ?, ?, NULL, 0, ?, ?)",
                id, storeId, orderId, reshipmentId, trackingNo, carrier, status,
                shippedAt == null ? null : Timestamp.valueOf(shippedAt), ts, ts);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    public record ReshipmentRow(String id, String storeId, String orderId, String anomalyId,
                                String status, String approvalId, String createdBy, long version,
                                LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record ReshipmentItemRow(String id, String storeId, String reshipmentId,
                                    String orderItemId, String skuId, int quantity,
                                    LocalDateTime createdAt, LocalDateTime updatedAt) {
    }
}
