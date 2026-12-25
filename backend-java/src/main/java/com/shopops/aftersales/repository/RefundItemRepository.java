package com.shopops.aftersales.repository;

import com.shopops.aftersales.repository.RefundRows.OccupiedRefundItemRow;
import com.shopops.aftersales.repository.RefundRows.RefundItemInsert;
import com.shopops.aftersales.repository.RefundRows.RefundItemRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

@Repository
public class RefundItemRepository {
    private final JdbcTemplate jdbcTemplate;

    public RefundItemRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(RefundItemInsert row, LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO refund_items (id, store_id, refund_id, order_item_id, quantity, "
                        + "amount_cents, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.storeId(), row.refundId(), row.orderItemId(), row.quantity(),
                row.amountCents(), ts, ts);
    }

    public List<RefundItemRow> listByRefundId(String refundId) {
        return jdbcTemplate.query(
                "SELECT ri.order_item_id, ri.quantity, ri.amount_cents, oi.product_id, oi.sku_id, "
                        + "oi.title_snapshot, oi.spec_snapshot_json "
                        + "FROM refund_items ri JOIN order_items oi ON oi.id = ri.order_item_id "
                        + "WHERE ri.refund_id = ? ORDER BY ri.order_item_id ASC",
                (rs, rowNum) -> new RefundItemRow(
                        rs.getString("order_item_id"),
                        rs.getInt("quantity"),
                        rs.getLong("amount_cents"),
                        rs.getString("product_id"),
                        rs.getString("sku_id"),
                        rs.getString("title_snapshot"),
                        rs.getString("spec_snapshot_json")),
                refundId);
    }

    public List<OccupiedRefundItemRow> listOccupiedByOrderId(String orderId) {
        return jdbcTemplate.query(
                "SELECT ri.refund_id, ri.order_item_id, ri.quantity, ri.amount_cents, r.status "
                        + "FROM refund_items ri JOIN refunds r ON r.id = ri.refund_id "
                        + "WHERE r.order_id = ? "
                        + "AND r.status NOT IN ('FAILED','REJECTED','CANCELLED') "
                        + "ORDER BY ri.order_item_id ASC",
                (rs, rowNum) -> new OccupiedRefundItemRow(
                        rs.getString("refund_id"),
                        rs.getString("order_item_id"),
                        rs.getInt("quantity"),
                        rs.getLong("amount_cents"),
                        rs.getString("status")),
                orderId);
    }
}
