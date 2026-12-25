package com.shopops.aftersales.repository;

import com.shopops.aftersales.repository.RefundRows.RefundRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class RefundRepository {
    private static final String COLUMNS =
            "id, order_id, store_id, refund_type, status, reason_code, reason_text, amount_cents, "
                    + "item_refund_cents, freight_refund_cents, approval_id, requester_user_id, "
                    + "idempotency_key, payment_refund_no, external_refund_no, callback_id, "
                    + "failure_reason, completed_at, version, created_at, updated_at";
    private static final RowMapper<RefundRow> MAPPER = (rs, rowNum) -> new RefundRow(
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
            rs.getString("idempotency_key"),
            rs.getString("payment_refund_no"),
            rs.getString("external_refund_no"),
            rs.getString("callback_id"),
            rs.getString("failure_reason"),
            local(rs.getTimestamp("completed_at")),
            rs.getLong("version"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public RefundRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(RefundRow row) {
        jdbcTemplate.update(
                "INSERT INTO refunds (id, order_id, store_id, refund_type, status, reason_code, "
                        + "reason_text, amount_cents, item_refund_cents, freight_refund_cents, "
                        + "approval_id, requester_user_id, idempotency_key, payment_refund_no, "
                        + "external_refund_no, callback_id, failure_reason, completed_at, version, "
                        + "created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.orderId(), row.storeId(), row.refundType(), row.status(),
                row.reasonCode(), row.reasonText(), row.amountCents(), row.itemRefundCents(),
                row.freightRefundCents(), row.approvalId(), row.requesterUserId(),
                row.idempotencyKey(), row.paymentRefundNo(), row.externalRefundNo(),
                row.callbackId(), row.failureReason(), ts(row.completedAt()), row.version(),
                ts(row.createdAt()), ts(row.updatedAt()));
    }

    public Optional<RefundRow> findById(String id) {
        return queryOne("SELECT " + COLUMNS + " FROM refunds WHERE id = ?", id);
    }

    public Optional<RefundRow> findByIdForUpdate(String id) {
        return queryOne("SELECT " + COLUMNS + " FROM refunds WHERE id = ? FOR UPDATE", id);
    }

    public Optional<RefundRow> findByApprovalId(String approvalId) {
        return queryOne("SELECT " + COLUMNS + " FROM refunds WHERE approval_id = ?", approvalId);
    }

    public Optional<RefundRow> findByApprovalIdForUpdate(String approvalId) {
        return queryOne("SELECT " + COLUMNS + " FROM refunds WHERE approval_id = ? FOR UPDATE",
                approvalId);
    }

    public Optional<RefundRow> findByCallbackId(String callbackId) {
        return queryOne("SELECT " + COLUMNS + " FROM refunds WHERE callback_id = ?", callbackId);
    }

    public List<RefundRow> listByOrderId(String orderId) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM refunds WHERE order_id = ? "
                        + "ORDER BY created_at ASC, id ASC", MAPPER, orderId);
    }

    public int markApproved(String id, long expectedVersion, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE refunds SET status = 'APPROVED', version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = 'PENDING_APPROVAL' AND version = ?",
                ts(now), id, expectedVersion);
    }

    public int markRejected(String id, long expectedVersion, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE refunds SET status = 'REJECTED', version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = 'PENDING_APPROVAL' AND version = ?",
                ts(now), id, expectedVersion);
    }

    public int markCancelled(String id, String expectedStatus, long expectedVersion,
                             String failureReason, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE refunds SET status = 'CANCELLED', failure_reason = ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND status = ? AND version = ?",
                failureReason, ts(now), id, expectedStatus, expectedVersion);
    }

    public int markAwaitingReturn(String id, long expectedVersion, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE refunds SET status = 'AWAITING_RETURN', version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = 'APPROVED' AND version = ?",
                ts(now), id, expectedVersion);
    }

    public int markInspecting(String id, long expectedVersion, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE refunds SET status = 'INSPECTING', version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = 'AWAITING_RETURN' AND version = ?",
                ts(now), id, expectedVersion);
    }

    public int markRefunding(String id, String expectedStatus, long expectedVersion,
                             String paymentRefundNo, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE refunds SET status = 'REFUNDING', payment_refund_no = ?, "
                        + "failure_reason = NULL, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = ? AND version = ?",
                paymentRefundNo, ts(now), id, expectedStatus, expectedVersion);
    }

    public int markSucceeded(String id, long expectedVersion, String callbackId,
                             String externalRefundNo, LocalDateTime completedAt, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE refunds SET status = 'SUCCEEDED', callback_id = ?, external_refund_no = ?, "
                        + "completed_at = ?, failure_reason = NULL, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND status = 'REFUNDING' AND version = ?",
                callbackId, externalRefundNo, ts(completedAt), ts(now), id, expectedVersion);
    }

    public int markFailedFromRefunding(String id, long expectedVersion, String callbackId,
                                       String failureReason, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE refunds SET status = 'FAILED', callback_id = COALESCE(?, callback_id), "
                        + "failure_reason = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = 'REFUNDING' AND version = ?",
                callbackId, failureReason, ts(now), id, expectedVersion);
    }

    public int markFailedFromInspecting(String id, long expectedVersion, String failureReason,
                                        LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE refunds SET status = 'FAILED', failure_reason = ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND status = 'INSPECTING' AND version = ?",
                failureReason, ts(now), id, expectedVersion);
    }

    public int markFailedFromRefundingManual(String id, long expectedVersion, String failureReason,
                                             LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE refunds SET status = 'FAILED', failure_reason = ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND status = 'REFUNDING' AND version = ?",
                failureReason, ts(now), id, expectedVersion);
    }

    public List<RefundRow> listByStore(String storeId, LocalDateTime from, LocalDateTime to,
                                       String status, String refundType, String sort,
                                       int limit, long offset) {
        Filter filter = buildFilter(storeId, from, to, status, refundType);
        String orderBy = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC"
                : "ORDER BY created_at DESC, id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM refunds WHERE " + filter.where() + " " + orderBy
                        + " LIMIT ? OFFSET ?",
                MAPPER, args.toArray());
    }

    public long countByStore(String storeId, LocalDateTime from, LocalDateTime to, String status,
                             String refundType) {
        Filter filter = buildFilter(storeId, from, to, status, refundType);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM refunds WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    private static Filter buildFilter(String storeId, LocalDateTime from, LocalDateTime to,
                                      String status, String refundType) {
        StringBuilder where = new StringBuilder("store_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        if (from != null) {
            where.append(" AND created_at >= ?");
            args.add(ts(from));
        }
        if (to != null) {
            where.append(" AND created_at <= ?");
            args.add(ts(to));
        }
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status);
        }
        if (refundType != null) {
            where.append(" AND refund_type = ?");
            args.add(refundType);
        }
        return new Filter(where.toString(), args);
    }

    private Optional<RefundRow> queryOne(String sql, Object... args) {
        return jdbcTemplate.query(sql, MAPPER, args).stream().findFirst();
    }

    private static Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private record Filter(String where, List<Object> args) {
    }
}
