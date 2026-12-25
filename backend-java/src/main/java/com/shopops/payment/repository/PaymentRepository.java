package com.shopops.payment.repository;

import com.shopops.payment.repository.PaymentRows.PaymentRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class PaymentRepository {
    private static final String COLUMNS = "id, order_id, store_id, user_id, amount_cents, attempt_no, "
            + "status, channel, external_payment_no, callback_id, idempotency_key, paid_at, version, "
            + "created_at, updated_at";

    private static final RowMapper<PaymentRow> MAPPER = (rs, rowNum) -> new PaymentRow(
            rs.getString("id"),
            rs.getString("order_id"),
            rs.getString("store_id"),
            rs.getString("user_id"),
            rs.getLong("amount_cents"),
            rs.getInt("attempt_no"),
            rs.getString("status"),
            rs.getString("channel"),
            rs.getString("external_payment_no"),
            rs.getString("callback_id"),
            rs.getString("idempotency_key"),
            local(rs.getTimestamp("paid_at")),
            rs.getLong("version"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public PaymentRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<PaymentRow> findByOrderId(String orderId) {
        return queryOne("SELECT " + COLUMNS + " FROM payments WHERE order_id = ?", orderId);
    }

    public Optional<PaymentRow> findByOrderIdForUpdate(String orderId) {
        return queryOne("SELECT " + COLUMNS + " FROM payments WHERE order_id = ? FOR UPDATE", orderId);
    }

    public Optional<PaymentRow> findById(String id) {
        return queryOne("SELECT " + COLUMNS + " FROM payments WHERE id = ?", id);
    }

    public Optional<PaymentRow> findByIdForUpdate(String id) {
        return queryOne("SELECT " + COLUMNS + " FROM payments WHERE id = ? FOR UPDATE", id);
    }

    public Optional<PaymentRow> findByCallbackId(String callbackId) {
        return queryOne("SELECT " + COLUMNS + " FROM payments WHERE callback_id = ?", callbackId);
    }

    public void insert(PaymentRow row) {
        jdbcTemplate.update(
                "INSERT INTO payments (id, order_id, store_id, user_id, amount_cents, attempt_no, status, "
                        + "channel, external_payment_no, callback_id, idempotency_key, paid_at, version, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.orderId(), row.storeId(), row.userId(), row.amountCents(),
                row.attemptNo(), row.status(), row.channel(), row.externalPaymentNo(),
                row.callbackId(), row.idempotencyKey(), ts(row.paidAt()), row.version(),
                ts(row.createdAt()), ts(row.updatedAt()));
    }

    public int updateRetry(String orderId, long expectedVersion, long amountCents, String channel,
                           String externalPaymentNo, String idempotencyKey, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE payments SET attempt_no = attempt_no + 1, status = 'PENDING', amount_cents = ?, "
                        + "channel = ?, external_payment_no = ?, callback_id = NULL, paid_at = NULL, "
                        + "idempotency_key = ?, version = version + 1, updated_at = ? "
                        + "WHERE order_id = ? AND status IN ('FAILED','TIMEOUT') AND version = ?",
                amountCents, channel, externalPaymentNo, idempotencyKey, ts(now), orderId,
                expectedVersion);
    }

    public int markSucceeded(String id, long expectedVersion, int expectedAttemptNo,
                             String callbackId, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE payments SET status = 'SUCCEEDED', callback_id = ?, paid_at = ?, "
                        + "version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = 'PENDING' AND attempt_no = ? AND version = ?",
                callbackId, ts(now), ts(now), id, expectedAttemptNo, expectedVersion);
    }

    public int markFailed(String id, long expectedVersion, int expectedAttemptNo,
                          String callbackId, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE payments SET status = 'FAILED', callback_id = ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND status = 'PENDING' AND attempt_no = ? "
                        + "AND version = ?",
                callbackId, ts(now), id, expectedAttemptNo, expectedVersion);
    }

    public int markCancelledIfPending(String orderId, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE payments SET status = 'CANCELLED', version = version + 1, updated_at = ? "
                        + "WHERE order_id = ? AND status = 'PENDING'",
                ts(now), orderId);
    }

    public int markTimeoutIfPending(String orderId, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE payments SET status = 'TIMEOUT', version = version + 1, updated_at = ? "
                        + "WHERE order_id = ? AND status = 'PENDING'",
                ts(now), orderId);
    }

    public List<PaymentRow> findPendingCandidates(int limit) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM payments WHERE status = 'PENDING' "
                        + "ORDER BY created_at ASC, id ASC LIMIT ?",
                MAPPER, limit);
    }

    private Optional<PaymentRow> queryOne(String sql, Object... args) {
        return jdbcTemplate.query(sql, MAPPER, args).stream().findFirst();
    }

    private static Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
