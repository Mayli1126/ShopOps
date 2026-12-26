package com.shopops.approval.repository;

import com.shopops.approval.repository.ApprovalRows.ApprovalEventRow;
import com.shopops.approval.repository.ApprovalRows.ApprovalRow;
import com.shopops.common.id.UuidV7;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class ApprovalRepository {
    private static final String DISPLAY_NAME =
            "CASE WHEN u.nickname IS NOT NULL AND TRIM(u.nickname) <> '' THEN u.nickname ELSE u.username END";

    private final JdbcTemplate jdbcTemplate;

    public ApprovalRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insertApproval(ApprovalRow row) {
        jdbcTemplate.update(
                "INSERT INTO approval_requests (id, store_id, approval_mode, action_type, biz_type, "
                        + "biz_id, expected_biz_version, params_json, params_hash, request_key, "
                        + "risk_level, summary, evidence_json, requester_user_id, agent_run_id, "
                        + "checkpoint_id, status, expires_at, decided_by, decided_at, decision_comment, "
                        + "execution_attempts, execution_error_type, execution_error_message, "
                        + "execution_result_json, executed_at, consumed_at, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.storeId(), row.approvalMode(), row.actionType(), row.bizType(),
                row.bizId(), row.expectedBizVersion(), row.paramsJson(), row.paramsHash(),
                row.requestKey(), row.riskLevel(), row.summary(), row.evidenceJson(),
                row.requesterUserId(), row.agentRunId(), row.checkpointId(), row.status(),
                ts(row.expiresAt()), row.decidedBy(), ts(row.decidedAt()), row.decisionComment(),
                row.executionAttempts(), row.executionErrorType(), row.executionErrorMessage(),
                row.executionResultJson(), ts(row.executedAt()), ts(row.consumedAt()), row.version(),
                ts(row.createdAt()), ts(row.updatedAt()));
    }

    public Optional<ApprovalRow> findById(String id) {
        List<ApprovalRow> rows = jdbcTemplate.query(
                "SELECT a.*, " + displayName("ru") + " AS requester_name, "
                        + displayName("du") + " AS decided_by_name "
                        + "FROM approval_requests a "
                        + "LEFT JOIN users ru ON ru.id = a.requester_user_id "
                        + "LEFT JOIN users du ON du.id = a.decided_by WHERE a.id = ?",
                (rs, rowNum) -> mapApproval(rs), id);
        return rows.stream().findFirst();
    }

    public Optional<ApprovalRow> findByIdForUpdate(String id) {
        List<ApprovalRow> rows = jdbcTemplate.query(
                "SELECT a.*, NULL AS requester_name, NULL AS decided_by_name "
                        + "FROM approval_requests a WHERE a.id = ? FOR UPDATE",
                (rs, rowNum) -> mapApproval(rs), id);
        return rows.stream().findFirst();
    }

    public Optional<ApprovalRow> findCurrentByBiz(String storeId, String bizType, String bizId) {
        List<ApprovalRow> rows = jdbcTemplate.query(
                "SELECT a.*, " + displayName("ru") + " AS requester_name, "
                        + displayName("du") + " AS decided_by_name "
                        + "FROM approval_requests a "
                        + "LEFT JOIN users ru ON ru.id = a.requester_user_id "
                        + "LEFT JOIN users du ON du.id = a.decided_by "
                        + "WHERE a.store_id = ? AND a.biz_type = ? AND a.biz_id = ? "
                        + "AND a.status IN ('PENDING','APPROVED') "
                        + "ORDER BY a.created_at DESC, a.id DESC LIMIT 1",
                (rs, rowNum) -> mapApproval(rs), storeId, bizType, bizId);
        return rows.stream().findFirst();
    }

    public Optional<ApprovalRow> findByRequestKey(String requestKey) {
        List<ApprovalRow> rows = jdbcTemplate.query(
                "SELECT a.*, " + displayName("ru") + " AS requester_name, "
                        + displayName("du") + " AS decided_by_name "
                        + "FROM approval_requests a "
                        + "LEFT JOIN users ru ON ru.id = a.requester_user_id "
                        + "LEFT JOIN users du ON du.id = a.decided_by WHERE a.request_key = ?",
                (rs, rowNum) -> mapApproval(rs), requestKey);
        return rows.stream().findFirst();
    }

    public List<ApprovalRow> list(String storeId, String status, String mode, String bizType,
                                  String sort, int limit, long offset) {
        List<Object> args = new ArrayList<>();
        String where = buildWhere(storeId, status, mode, bizType, args);
        args.add(limit);
        args.add(offset);
        String order = "created_at".equals(sort)
                ? "ORDER BY a.created_at ASC, a.id ASC"
                : "ORDER BY a.created_at DESC, a.id ASC";
        return jdbcTemplate.query(
                "SELECT a.*, " + displayName("ru") + " AS requester_name, "
                        + displayName("du") + " AS decided_by_name "
                        + "FROM approval_requests a "
                        + "LEFT JOIN users ru ON ru.id = a.requester_user_id "
                        + "LEFT JOIN users du ON du.id = a.decided_by "
                        + where + " " + order + " LIMIT ? OFFSET ?",
                (rs, rowNum) -> mapApproval(rs), args.toArray());
    }

    public long count(String storeId, String status, String mode, String bizType) {
        List<Object> args = new ArrayList<>();
        String where = buildWhere(storeId, status, mode, bizType, args);
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM approval_requests a " + where, Long.class, args.toArray());
        return total == null ? 0L : total;
    }

    private static String buildWhere(String storeId, String status, String mode, String bizType,
                                     List<Object> args) {
        StringBuilder where = new StringBuilder("WHERE a.store_id = ?");
        args.add(storeId);
        if (status != null) {
            where.append(" AND a.status = ?");
            args.add(status);
        }
        if (mode != null) {
            where.append(" AND a.approval_mode = ?");
            args.add(mode);
        }
        if (bizType != null) {
            where.append(" AND a.biz_type = ?");
            args.add(bizType);
        }
        return where.toString();
    }

    public int transitionDecision(String id, String expectedStatus, String newStatus,
                                  String decidedBy, LocalDateTime decidedAt, String comment,
                                  long expectedVersion, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE approval_requests SET status = ?, decided_by = ?, decided_at = ?, "
                        + "decision_comment = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = ? AND version = ? AND consumed_at IS NULL",
                newStatus, decidedBy, ts(decidedAt), comment, ts(now), id, expectedStatus,
                expectedVersion);
    }

    public int markExecuted(String id, long expectedVersion, LocalDateTime now, String resultJson) {
        return jdbcTemplate.update(
                "UPDATE approval_requests SET status = 'EXECUTED', executed_at = ?, consumed_at = ?, "
                        + "execution_result_json = ?, execution_error_type = NULL, "
                        + "execution_error_message = NULL, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = 'APPROVED' AND version = ? AND consumed_at IS NULL",
                ts(now), ts(now), resultJson, ts(now), id, expectedVersion);
    }

    public int markRetry(String id, long expectedVersion, int attempts, String errorType,
                         String errorMessage, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE approval_requests SET execution_attempts = ?, execution_error_type = ?, "
                        + "execution_error_message = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = 'APPROVED' AND version = ?",
                attempts, errorType, errorMessage, ts(now), id, expectedVersion);
    }

    public int markExecutionFailed(String id, long expectedVersion, int attempts, String errorType,
                                   String errorMessage, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE approval_requests SET status = 'EXECUTION_FAILED', execution_attempts = ?, "
                        + "execution_error_type = ?, execution_error_message = ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND status = 'APPROVED' AND version = ?",
                attempts, errorType, errorMessage, ts(now), id, expectedVersion);
    }

    public int markExpired(String id, long expectedVersion, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE approval_requests SET status = 'EXPIRED', version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status IN ('PENDING','APPROVED') AND version = ?",
                ts(now), id, expectedVersion);
    }

    public void insertEvent(String storeId, String approvalId, String eventType, String actorId,
                            String comment, LocalDateTime now) {
        jdbcTemplate.update(
                "INSERT INTO approval_events (id, store_id, approval_id, event_type, actor_id, "
                        + "comment, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                UuidV7.nextString(), storeId, approvalId, eventType, actorId, comment,
                ts(now), ts(now));
    }

    public List<ApprovalEventRow> listEvents(String approvalId, int limit, long offset) {
        return jdbcTemplate.query(
                "SELECT e.*, " + displayName("u") + " AS actor_name FROM approval_events e "
                        + "LEFT JOIN users u ON u.id = e.actor_id "
                        + "WHERE e.approval_id = ? ORDER BY e.created_at ASC, e.id ASC "
                        + "LIMIT ? OFFSET ?",
                (rs, rowNum) -> mapEvent(rs), approvalId, limit, offset);
    }

    public long countEvents(String approvalId) {
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM approval_events WHERE approval_id = ?", Long.class, approvalId);
        return total == null ? 0L : total;
    }

    public Optional<ApprovalEventRow> findLatestRetryEvent(String approvalId) {
        List<ApprovalEventRow> rows = jdbcTemplate.query(
                "SELECT e.*, NULL AS actor_name FROM approval_events e "
                        + "WHERE e.approval_id = ? AND e.event_type = 'EXECUTION_RETRY_SCHEDULED' "
                        + "ORDER BY e.created_at DESC, e.id DESC LIMIT 1",
                (rs, rowNum) -> mapEvent(rs), approvalId);
        return rows.stream().findFirst();
    }

    public List<String> findExpiredCandidateIds(LocalDateTime now, int limit) {
        return jdbcTemplate.query(
                "SELECT id FROM approval_requests WHERE status IN ('PENDING','APPROVED') "
                        + "AND expires_at <= ? ORDER BY expires_at ASC, id ASC LIMIT ?",
                (rs, rowNum) -> rs.getString("id"), ts(now), limit);
    }

    public List<ApprovalRow> findApprovedCandidates(int limit) {
        return jdbcTemplate.query(
                "SELECT a.*, NULL AS requester_name, NULL AS decided_by_name "
                        + "FROM approval_requests a WHERE a.status = 'APPROVED' "
                        + "ORDER BY a.updated_at ASC, a.id ASC LIMIT ?",
                (rs, rowNum) -> mapApproval(rs), limit);
    }

    private static String displayName(String alias) {
        return "CASE WHEN " + alias + ".nickname IS NOT NULL AND TRIM(" + alias
                + ".nickname) <> '' THEN " + alias + ".nickname ELSE " + alias + ".username END";
    }

    private static ApprovalRow mapApproval(ResultSet rs) throws SQLException {
        return new ApprovalRow(
                rs.getString("id"),
                rs.getString("store_id"),
                rs.getString("approval_mode"),
                rs.getString("action_type"),
                rs.getString("biz_type"),
                rs.getString("biz_id"),
                nullableLong(rs, "expected_biz_version"),
                rs.getString("params_json"),
                rs.getString("params_hash"),
                rs.getString("request_key"),
                rs.getString("risk_level"),
                rs.getString("summary"),
                rs.getString("evidence_json"),
                rs.getString("requester_user_id"),
                rs.getString("requester_name"),
                rs.getString("agent_run_id"),
                rs.getString("checkpoint_id"),
                rs.getString("status"),
                local(rs.getTimestamp("expires_at")),
                rs.getString("decided_by"),
                rs.getString("decided_by_name"),
                local(rs.getTimestamp("decided_at")),
                rs.getString("decision_comment"),
                rs.getInt("execution_attempts"),
                rs.getString("execution_error_type"),
                rs.getString("execution_error_message"),
                rs.getString("execution_result_json"),
                local(rs.getTimestamp("executed_at")),
                local(rs.getTimestamp("consumed_at")),
                rs.getLong("version"),
                local(rs.getTimestamp("created_at")),
                local(rs.getTimestamp("updated_at")));
    }

    private static ApprovalEventRow mapEvent(ResultSet rs) throws SQLException {
        return new ApprovalEventRow(
                rs.getString("id"),
                rs.getString("store_id"),
                rs.getString("approval_id"),
                rs.getString("event_type"),
                rs.getString("actor_id"),
                rs.getString("actor_name"),
                rs.getString("comment"),
                local(rs.getTimestamp("created_at")),
                local(rs.getTimestamp("updated_at")));
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        return value == null ? null : ((Number) value).longValue();
    }

    private static Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
