package com.shopops.support.repository;

import com.shopops.support.repository.SupportRows.NotificationRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class NotificationRepository {
    private static final String COLUMNS =
            "id, store_id, user_id, audience, notification_type, title, content, payload_json, "
                    + "status, read_at, created_at, updated_at";
    private static final RowMapper<NotificationRow> MAPPER = (rs, rowNum) -> new NotificationRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("user_id"),
            rs.getString("audience"),
            rs.getString("notification_type"),
            rs.getString("title"),
            rs.getString("content"),
            rs.getString("payload_json"),
            rs.getString("status"),
            local(rs.getTimestamp("read_at")),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public NotificationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(String id, String storeId, String userId, String audience,
                       String notificationType, String title, String content, String payloadJson,
                       String status, LocalDateTime readAt, LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO notifications (id, store_id, user_id, audience, notification_type, "
                        + "title, content, payload_json, status, read_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, storeId, userId, audience, notificationType, title, content, payloadJson,
                status, readAt == null ? null : Timestamp.valueOf(readAt), ts, ts);
    }

    public Optional<NotificationRow> findById(String id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM notifications WHERE id = ?",
                MAPPER, id).stream().findFirst();
    }

    public Optional<NotificationRow> findByIdForUpdate(String id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM notifications WHERE id = ? FOR UPDATE",
                MAPPER, id).stream().findFirst();
    }

    public int markRead(String id, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE notifications SET status = 'READ', read_at = ?, updated_at = ? "
                        + "WHERE id = ? AND status <> 'READ'",
                Timestamp.valueOf(now), Timestamp.valueOf(now), id);
    }

    public long count(String storeId, String userId, String audience, String status) {
        Filter filter = filter(storeId, userId, audience, status);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    public List<NotificationRow> list(String storeId, String userId, String audience, String status,
                                      String sort, int limit, long offset) {
        Filter filter = filter(storeId, userId, audience, status);
        String order = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC" : "ORDER BY created_at DESC, id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM notifications WHERE " + filter.where() + " " + order
                        + " LIMIT ? OFFSET ?", MAPPER, args.toArray());
    }

    private static Filter filter(String storeId, String userId, String audience, String status) {
        StringBuilder where = new StringBuilder("1 = 1");
        List<Object> args = new ArrayList<>();
        if (storeId != null) {
            where.append(" AND store_id = ?");
            args.add(storeId);
        }
        if (userId != null) {
            where.append(" AND user_id = ?");
            args.add(userId);
        }
        if (audience != null) {
            where.append(" AND audience = ?");
            args.add(audience);
        }
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status);
        }
        return new Filter(where.toString(), args);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private record Filter(String where, List<Object> args) {
    }
}
