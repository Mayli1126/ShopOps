package com.shopops.common.outbox;

import com.shopops.common.logging.LogSanitizer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** Row-locked SQL access used by the minimal outbox relay. */
@Repository
public class OutboxRelayRepository {
    private static final String COLUMNS =
            "id, event_id, event_type, store_id, aggregate_type, aggregate_id, "
                    + "aggregate_version, trace_id, payload_json, status, retry_count, "
                    + "next_attempt_at, last_error, published_at, created_at, updated_at";
    private static final RowMapper<OutboxEventRow> MAPPER = (rs, rowNum) -> new OutboxEventRow(
            rs.getString("id"),
            rs.getString("event_id"),
            rs.getString("event_type"),
            rs.getString("store_id"),
            rs.getString("aggregate_type"),
            rs.getString("aggregate_id"),
            rs.getLong("aggregate_version"),
            rs.getString("trace_id"),
            rs.getString("payload_json"),
            rs.getString("status"),
            rs.getInt("retry_count"),
            local(rs, "next_attempt_at"),
            rs.getString("last_error"),
            local(rs, "published_at"),
            local(rs, "created_at"),
            local(rs, "updated_at"));

    private final JdbcTemplate jdbcTemplate;

    public OutboxRelayRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<String> listDueIds(LocalDateTime now, int limit) {
        return jdbcTemplate.query(
                "SELECT id FROM outbox_events WHERE status = 'PENDING' "
                        + "AND (next_attempt_at IS NULL OR next_attempt_at <= ?) "
                        + "ORDER BY created_at ASC, id ASC LIMIT ?",
                (rs, rowNum) -> rs.getString("id"), now, limit);
    }

    /** Locks one row in FOR UPDATE; callers must recheck status and next_attempt_at. */
    public Optional<OutboxEventRow> lockById(String id) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM outbox_events WHERE id = ? FOR UPDATE",
                MAPPER, id).stream().findFirst();
    }

    public int markPublished(String id, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE outbox_events SET status = 'PUBLISHED', published_at = ?, last_error = NULL, "
                        + "next_attempt_at = NULL, updated_at = ? WHERE id = ? AND status = 'PENDING'",
                now, now, id);
    }

    public int markFailed(String id, int retryCount, LocalDateTime nextAttemptAt,
                          String lastError, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE outbox_events SET retry_count = ?, next_attempt_at = ?, last_error = ?, "
                        + "updated_at = ? WHERE id = ? AND status = 'PENDING'",
                retryCount, nextAttemptAt, normaliseError(lastError), now, id);
    }

    public OutboxEventRow findById(String id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM outbox_events WHERE id = ?",
                MAPPER, id).stream().findFirst().orElse(null);
    }

    private static String normaliseError(String error) {
        if (error == null || error.isBlank()) {
            return "publish failed";
        }
        String safe = LogSanitizer.sanitizeMessage(error)
                .replaceAll("[\\r\\n\\t]+", " ").trim();
        return safe.length() > 1024 ? safe.substring(0, 1024) : safe;
    }

    private static LocalDateTime local(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        return rs.getObject(column, LocalDateTime.class);
    }
}
