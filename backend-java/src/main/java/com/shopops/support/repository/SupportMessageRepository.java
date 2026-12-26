package com.shopops.support.repository;

import com.shopops.support.repository.SupportRows.MessageRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class SupportMessageRepository {
    private static final String COLUMNS =
            "id, ticket_id, store_id, sender_type, sender_id, content, citations_json, status, "
                    + "run_id, sent_at, created_at, updated_at";
    private static final RowMapper<MessageRow> MAPPER = (rs, rowNum) -> new MessageRow(
            rs.getString("id"),
            rs.getString("ticket_id"),
            rs.getString("store_id"),
            rs.getString("sender_type"),
            rs.getString("sender_id"),
            rs.getString("content"),
            rs.getString("citations_json"),
            rs.getString("status"),
            rs.getString("run_id"),
            local(rs.getTimestamp("sent_at")),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public SupportMessageRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(String id, String ticketId, String storeId, String senderType,
                       String senderId, String content, String citationsJson, String status,
                       String runId, LocalDateTime sentAt, LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO support_messages (id, ticket_id, store_id, sender_type, sender_id, "
                        + "content, citations_json, status, run_id, sent_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, ticketId, storeId, senderType, senderId, content, citationsJson, status, runId,
                sentAt == null ? null : Timestamp.valueOf(sentAt), ts, ts);
    }

    public Optional<MessageRow> findById(String id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM support_messages WHERE id = ?",
                MAPPER, id).stream().findFirst();
    }

    public Optional<MessageRow> findByIdForUpdate(String id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM support_messages WHERE id = ? FOR UPDATE",
                MAPPER, id).stream().findFirst();
    }

    public List<MessageRow> listByTicket(String ticketId) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM support_messages WHERE ticket_id = ? "
                        + "ORDER BY created_at ASC, id ASC", MAPPER, ticketId);
    }

    public int markSent(String id, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE support_messages SET status = 'SENT', sent_at = ?, updated_at = ? "
                        + "WHERE id = ? AND status = 'DRAFT'",
                Timestamp.valueOf(now), Timestamp.valueOf(now), id);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
