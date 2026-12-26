package com.shopops.support.repository;

import com.shopops.support.repository.SupportRows.TicketRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class SupportTicketRepository {
    private static final String COLUMNS =
            "id, store_id, user_id, order_id, intent, priority, status, assignee_id, channel, "
                    + "last_agent_run_id, closed_at, version, created_at, updated_at";
    private static final RowMapper<TicketRow> MAPPER = (rs, rowNum) -> new TicketRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("user_id"),
            rs.getString("order_id"),
            rs.getString("intent"),
            rs.getString("priority"),
            rs.getString("status"),
            rs.getString("assignee_id"),
            rs.getString("channel"),
            rs.getString("last_agent_run_id"),
            local(rs.getTimestamp("closed_at")),
            rs.getLong("version"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public SupportTicketRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(String id, String storeId, String userId, String orderId, String intent,
                       String priority, String status, String assigneeId, String channel,
                       String lastAgentRunId, LocalDateTime closedAt, LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO support_tickets (id, store_id, user_id, order_id, intent, priority, "
                        + "status, assignee_id, channel, last_agent_run_id, closed_at, version, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)",
                id, storeId, userId, orderId, intent, priority, status, assigneeId, channel,
                lastAgentRunId, closedAt == null ? null : Timestamp.valueOf(closedAt), ts, ts);
    }

    public Optional<TicketRow> findById(String id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM support_tickets WHERE id = ?",
                MAPPER, id).stream().findFirst();
    }

    public Optional<TicketRow> findByIdForUpdate(String id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM support_tickets WHERE id = ? FOR UPDATE",
                MAPPER, id).stream().findFirst();
    }

    public int updateStatus(String id, long expectedVersion, String newStatus,
                            LocalDateTime closedAt, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE support_tickets SET status = ?, closed_at = ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND version = ?",
                newStatus, closedAt == null ? null : Timestamp.valueOf(closedAt),
                Timestamp.valueOf(now), id, expectedVersion);
    }

    public int updateAssignee(String id, long expectedVersion, String assigneeId,
                              LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE support_tickets SET assignee_id = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ?",
                assigneeId, Timestamp.valueOf(now), id, expectedVersion);
    }

    public long count(String storeId, String userId, String status, String priority, String intent) {
        Filter filter = filter(storeId, userId, status, priority, intent);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM support_tickets WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    public List<TicketRow> list(String storeId, String userId, String status, String priority,
                                String intent, String sort, int limit, long offset) {
        Filter filter = filter(storeId, userId, status, priority, intent);
        String order = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC" : "ORDER BY created_at DESC, id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM support_tickets WHERE " + filter.where() + " "
                        + order + " LIMIT ? OFFSET ?", MAPPER, args.toArray());
    }

    private static Filter filter(String storeId, String userId, String status, String priority,
                                 String intent) {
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
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status);
        }
        if (priority != null) {
            where.append(" AND priority = ?");
            args.add(priority);
        }
        if (intent != null) {
            where.append(" AND intent = ?");
            args.add(intent);
        }
        return new Filter(where.toString(), args);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private record Filter(String where, List<Object> args) {
    }
}
