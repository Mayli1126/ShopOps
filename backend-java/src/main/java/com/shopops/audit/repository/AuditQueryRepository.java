package com.shopops.audit.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Repository
public class AuditQueryRepository {
    private static final RowMapper<AuditRow> MAPPER = (rs, rowNum) -> new AuditRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("actor_type"),
            rs.getString("actor_id"),
            rs.getString("source"),
            rs.getString("biz_type"),
            rs.getString("biz_id"),
            rs.getString("action"),
            rs.getString("before_json"),
            rs.getString("after_json"),
            rs.getString("approval_id"),
            rs.getString("run_id"),
            rs.getString("trace_id"),
            local(rs.getTimestamp("created_at")));

    private final JdbcTemplate jdbcTemplate;

    public AuditQueryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public long count(String storeId, String bizType, String bizId, String action,
                      String actorType, String actorId, String traceId, LocalDateTime from,
                      LocalDateTime to) {
        Filter filter = filter(storeId, bizType, bizId, action, actorType, actorId, traceId,
                from, to);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    public List<AuditRow> list(String storeId, String bizType, String bizId, String action,
                               String actorType, String actorId, String traceId,
                               LocalDateTime from, LocalDateTime to, String sort, int limit,
                               long offset) {
        Filter filter = filter(storeId, bizType, bizId, action, actorType, actorId, traceId,
                from, to);
        String order = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC" : "ORDER BY created_at DESC, id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT id, store_id, actor_type, actor_id, source, biz_type, biz_id, action, "
                        + "before_json, after_json, approval_id, run_id, trace_id, created_at "
                        + "FROM audit_logs WHERE " + filter.where() + " " + order
                        + " LIMIT ? OFFSET ?", MAPPER, args.toArray());
    }

    private static Filter filter(String storeId, String bizType, String bizId, String action,
                                 String actorType, String actorId, String traceId,
                                 LocalDateTime from, LocalDateTime to) {
        StringBuilder where = new StringBuilder("store_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        if (bizType != null) {
            where.append(" AND biz_type = ?");
            args.add(bizType);
        }
        if (bizId != null) {
            where.append(" AND biz_id = ?");
            args.add(bizId);
        }
        if (action != null) {
            where.append(" AND action = ?");
            args.add(action);
        }
        if (actorType != null) {
            where.append(" AND actor_type = ?");
            args.add(actorType);
        }
        if (actorId != null) {
            where.append(" AND actor_id = ?");
            args.add(actorId);
        }
        if (traceId != null) {
            where.append(" AND trace_id = ?");
            args.add(traceId);
        }
        if (from != null) {
            where.append(" AND created_at >= ?");
            args.add(Timestamp.valueOf(from));
        }
        if (to != null) {
            where.append(" AND created_at <= ?");
            args.add(Timestamp.valueOf(to));
        }
        return new Filter(where.toString(), args);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private record Filter(String where, List<Object> args) {
    }

    public record AuditRow(String id, String storeId, String actorType, String actorId,
                           String source, String bizType, String bizId, String action,
                           String beforeJson, String afterJson, String approvalId, String runId,
                           String traceId, LocalDateTime createdAt) {
    }
}
