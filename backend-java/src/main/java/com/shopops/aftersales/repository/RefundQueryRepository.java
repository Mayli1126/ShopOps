package com.shopops.aftersales.repository;

import com.shopops.aftersales.dto.RefundSummaryResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

/** T10 read-only refund checks (active-refund ship guard and Order.refunds projection). */
@Repository
public class RefundQueryRepository {
    private static final String ACTIVE_STATUSES = "'PENDING_APPROVAL','APPROVED','REFUNDING'";

    private final JdbcTemplate jdbcTemplate;

    public RefundQueryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean hasActiveRefund(String orderId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM refunds WHERE order_id = ? AND status IN (" + ACTIVE_STATUSES + ")",
                Integer.class, orderId);
        return count != null && count > 0;
    }

    public List<RefundSummaryResponse> listByOrderId(String orderId) {
        return jdbcTemplate.query(
                "SELECT id, order_id, store_id, refund_type, status, reason_code, reason_text, "
                        + "amount_cents, item_refund_cents, freight_refund_cents, approval_id, "
                        + "requester_user_id, payment_refund_no, failure_reason, completed_at, "
                        + "created_at, updated_at FROM refunds WHERE order_id = ? "
                        + "ORDER BY created_at ASC, id ASC",
                (rs, rowNum) -> new RefundSummaryResponse(
                        rs.getString("id"),
                        rs.getString("order_id"),
                        rs.getString("store_id"),
                        rs.getString("refund_type"),
                        rs.getString("status"),
                        rs.getString("reason_code"),
                        rs.getString("reason_text"),
                        rs.getLong("amount_cents"),
                        rs.getLong("item_refund_cents"),
                        rs.getLong("freight_refund_cents"),
                        rs.getString("approval_id"),
                        rs.getString("requester_user_id"),
                        rs.getString("payment_refund_no"),
                        rs.getString("failure_reason"),
                        local(rs.getTimestamp("completed_at")),
                        local(rs.getTimestamp("created_at")),
                        local(rs.getTimestamp("updated_at")),
                        List.of(),
                        null),
                orderId);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
