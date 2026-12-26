package com.shopops.anomaly.repository;

import com.shopops.anomaly.repository.AnomalyRows.ActionRow;
import com.shopops.anomaly.repository.AnomalyRows.TicketRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class AnomalyRepository {
    private static final String TICKET_COLUMNS =
            "id, store_id, anomaly_type, scope_type, scope_id, order_id, risk_level, priority, "
                    + "status, active_key, evidence_json, plan_json, first_detected_at, "
                    + "last_detected_at, closed_at, close_reason, version, created_at, updated_at";
    private static final RowMapper<TicketRow> TICKET_MAPPER = (rs, rowNum) -> new TicketRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("anomaly_type"),
            rs.getString("scope_type"),
            rs.getString("scope_id"),
            rs.getString("order_id"),
            rs.getString("risk_level"),
            rs.getString("priority"),
            rs.getString("status"),
            rs.getString("active_key"),
            rs.getString("evidence_json"),
            rs.getString("plan_json"),
            local(rs.getTimestamp("first_detected_at")),
            local(rs.getTimestamp("last_detected_at")),
            local(rs.getTimestamp("closed_at")),
            rs.getString("close_reason"),
            rs.getLong("version"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));
    private static final String ACTION_COLUMNS =
            "id, ticket_id, store_id, action_type, params_json, status, approval_id, result_json, "
                    + "created_by, executed_at, version, created_at, updated_at";
    private static final RowMapper<ActionRow> ACTION_MAPPER = (rs, rowNum) -> new ActionRow(
            rs.getString("id"),
            rs.getString("ticket_id"),
            rs.getString("store_id"),
            rs.getString("action_type"),
            rs.getString("params_json"),
            rs.getString("status"),
            rs.getString("approval_id"),
            rs.getString("result_json"),
            rs.getString("created_by"),
            local(rs.getTimestamp("executed_at")),
            rs.getLong("version"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public AnomalyRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<TicketRow> findById(String id) {
        return jdbcTemplate.query("SELECT " + TICKET_COLUMNS + " FROM anomaly_tickets WHERE id = ?",
                TICKET_MAPPER, id).stream().findFirst();
    }

    public Optional<TicketRow> findByIdForUpdate(String id) {
        return jdbcTemplate.query("SELECT " + TICKET_COLUMNS
                + " FROM anomaly_tickets WHERE id = ? FOR UPDATE", TICKET_MAPPER, id)
                .stream().findFirst();
    }

    public Optional<TicketRow> findLatestOpenByOrder(String storeId, String orderId) {
        return jdbcTemplate.query("SELECT " + TICKET_COLUMNS + " FROM anomaly_tickets "
                        + "WHERE store_id = ? AND order_id = ? AND status <> 'CLOSED' "
                        + "ORDER BY created_at DESC, id DESC LIMIT 1",
                TICKET_MAPPER, storeId, orderId).stream().findFirst();
    }

    public Optional<TicketRow> findByActiveKey(String activeKey) {
        return jdbcTemplate.query("SELECT " + TICKET_COLUMNS
                + " FROM anomaly_tickets WHERE active_key = ?", TICKET_MAPPER, activeKey)
                .stream().findFirst();
    }

    public void insertOpen(String id, String storeId, String anomalyType, String scopeType,
                           String scopeId, String orderId, String riskLevel, String priority,
                           String activeKey, String evidenceJson, LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO anomaly_tickets (id, store_id, anomaly_type, scope_type, scope_id, "
                        + "order_id, risk_level, priority, status, active_key, evidence_json, "
                        + "plan_json, first_detected_at, last_detected_at, closed_at, close_reason, "
                        + "version, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, "
                        + "NULL, ?, ?, NULL, NULL, 0, ?, ?)",
                id, storeId, anomalyType, scopeType, scopeId, orderId, riskLevel, priority,
                activeKey, evidenceJson, ts, ts, ts, ts);
    }

    public int updateDetected(String id, String riskLevel, String priority, String evidenceJson,
                              LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE anomaly_tickets SET risk_level = ?, priority = ?, evidence_json = ?, "
                        + "last_detected_at = ?, version = version + 1, updated_at = ? WHERE id = ?",
                riskLevel, priority, evidenceJson, Timestamp.valueOf(now),
                Timestamp.valueOf(now), id);
    }

    public int updateStatus(String id, long expectedVersion, String newStatus,
                            LocalDateTime closedAt, String closeReason, String activeKey,
                            LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE anomaly_tickets SET status = ?, closed_at = ?, close_reason = ?, "
                        + "active_key = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ?",
                newStatus, closedAt == null ? null : Timestamp.valueOf(closedAt), closeReason,
                activeKey, Timestamp.valueOf(now), id, expectedVersion);
    }

    public int updatePlan(String id, long expectedVersion, String planJson, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE anomaly_tickets SET plan_json = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ?",
                planJson, Timestamp.valueOf(now), id, expectedVersion);
    }

    public long count(String storeId, LocalDateTime from, LocalDateTime to, String status,
                      String anomalyType, String riskLevel, String priority) {
        Filter filter = filter(storeId, from, to, status, anomalyType, riskLevel, priority);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM anomaly_tickets WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    public List<TicketRow> list(String storeId, LocalDateTime from, LocalDateTime to,
                                String status, String anomalyType, String riskLevel,
                                String priority, String sort, int limit, long offset) {
        Filter filter = filter(storeId, from, to, status, anomalyType, riskLevel, priority);
        String order = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC" : "ORDER BY created_at DESC, id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query("SELECT " + TICKET_COLUMNS + " FROM anomaly_tickets WHERE "
                + filter.where() + " " + order + " LIMIT ? OFFSET ?", TICKET_MAPPER, args.toArray());
    }

    public void insertAction(String id, String ticketId, String storeId, String actionType,
                             String paramsJson, String status, String approvalId, String resultJson,
                             String createdBy, LocalDateTime executedAt, LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO anomaly_actions (id, ticket_id, store_id, action_type, params_json, "
                        + "status, approval_id, result_json, created_by, executed_at, version, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)",
                id, ticketId, storeId, actionType, paramsJson, status, approvalId, resultJson,
                createdBy, executedAt == null ? null : Timestamp.valueOf(executedAt), ts, ts);
    }

    public Optional<ActionRow> findActionById(String id) {
        return jdbcTemplate.query("SELECT " + ACTION_COLUMNS + " FROM anomaly_actions WHERE id = ?",
                ACTION_MAPPER, id).stream().findFirst();
    }

    public List<ActionRow> findActionsByTicket(String ticketId) {
        return jdbcTemplate.query("SELECT " + ACTION_COLUMNS + " FROM anomaly_actions "
                + "WHERE ticket_id = ? ORDER BY created_at ASC, id ASC", ACTION_MAPPER, ticketId);
    }

    public long countActionsByTicket(String ticketId, String status) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM anomaly_actions WHERE ticket_id = ? AND status = ?",
                Long.class, ticketId, status);
        return count == null ? 0L : count;
    }

    private static Filter filter(String storeId, LocalDateTime from, LocalDateTime to,
                                 String status, String anomalyType, String riskLevel,
                                 String priority) {
        StringBuilder where = new StringBuilder("store_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        if (from != null) {
            where.append(" AND created_at >= ?");
            args.add(Timestamp.valueOf(from));
        }
        if (to != null) {
            where.append(" AND created_at <= ?");
            args.add(Timestamp.valueOf(to));
        }
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status);
        }
        if (anomalyType != null) {
            where.append(" AND anomaly_type = ?");
            args.add(anomalyType);
        }
        if (riskLevel != null) {
            where.append(" AND risk_level = ?");
            args.add(riskLevel);
        }
        if (priority != null) {
            where.append(" AND priority = ?");
            args.add(priority);
        }
        return new Filter(where.toString(), args);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private record Filter(String where, List<Object> args) {
    }
}
