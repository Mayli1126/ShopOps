package com.shopops.simulator.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class ResetBatchRepository {
    private static final String COLUMNS =
            "id, batch_id, scope, store_ids_json, status, requested_by, phase_a_started_at, "
                    + "phase_a_finished_at, phase_b_started_at, phase_b_finished_at, error_json, "
                    + "created_at, updated_at";
    private static final RowMapper<ResetBatchRow> MAPPER = (rs, rowNum) -> new ResetBatchRow(
            rs.getString("id"), rs.getString("batch_id"), rs.getString("scope"),
            rs.getString("store_ids_json"), rs.getString("status"),
            rs.getString("requested_by"), local(rs.getTimestamp("phase_a_started_at")),
            local(rs.getTimestamp("phase_a_finished_at")),
            local(rs.getTimestamp("phase_b_started_at")),
            local(rs.getTimestamp("phase_b_finished_at")), rs.getString("error_json"),
            local(rs.getTimestamp("created_at")), local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public ResetBatchRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<ResetBatchRow> findByBatchId(String batchId) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM reset_batches WHERE batch_id = ?",
                MAPPER, batchId).stream().findFirst();
    }

    public Optional<ResetBatchRow> findByBatchIdForUpdate(String batchId) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM reset_batches WHERE batch_id = ? FOR UPDATE",
                MAPPER, batchId).stream().findFirst();
    }

    public void insert(ResetBatchRow row) {
        jdbcTemplate.update(
                "INSERT INTO reset_batches (id, batch_id, scope, store_ids_json, status, "
                        + "requested_by, phase_a_started_at, phase_a_finished_at, phase_b_started_at, "
                        + "phase_b_finished_at, error_json, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.batchId(), row.scope(), row.storeIdsJson(), row.status(),
                row.requestedBy(), ts(row.phaseAStartedAt()), ts(row.phaseAFinishedAt()),
                ts(row.phaseBStartedAt()), ts(row.phaseBFinishedAt()), row.errorJson(),
                ts(row.createdAt()), ts(row.updatedAt()));
    }

    public int updatePhaseAFinished(String id, String status, LocalDateTime finishedAt,
                                    LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE reset_batches SET status = ?, phase_a_finished_at = ?, updated_at = ? "
                        + "WHERE id = ? AND status = 'STARTED'",
                status, ts(finishedAt), ts(now), id);
    }

    public int updatePhaseAFailed(String id, LocalDateTime finishedAt, String errorJson,
                                  LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE reset_batches SET status = 'FAILED', phase_a_finished_at = ?, "
                        + "error_json = ?, updated_at = ? WHERE id = ? AND status = 'STARTED'",
                ts(finishedAt), errorJson, ts(now), id);
    }

    public int updateAgentFailed(String id, LocalDateTime startedAt, LocalDateTime finishedAt,
                                 String errorJson, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE reset_batches SET phase_b_started_at = COALESCE(phase_b_started_at, ?), "
                        + "phase_b_finished_at = ?, error_json = ?, updated_at = ? "
                        + "WHERE id = ? AND status = 'AGENT_PENDING'",
                ts(startedAt), ts(finishedAt), errorJson, ts(now), id);
    }

    public int updateAgentSuccess(String id, LocalDateTime startedAt, LocalDateTime finishedAt,
                                  LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE reset_batches SET status = 'COMPLETED', "
                        + "phase_b_started_at = COALESCE(phase_b_started_at, ?), "
                        + "phase_b_finished_at = ?, error_json = NULL, updated_at = ? "
                        + "WHERE id = ? AND status = 'AGENT_PENDING'",
                ts(startedAt), ts(finishedAt), ts(now), id);
    }

    private static Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    public record ResetBatchRow(String id, String batchId, String scope, String storeIdsJson,
                                String status, String requestedBy, LocalDateTime phaseAStartedAt,
                                LocalDateTime phaseAFinishedAt, LocalDateTime phaseBStartedAt,
                                LocalDateTime phaseBFinishedAt, String errorJson,
                                LocalDateTime createdAt, LocalDateTime updatedAt) {
    }
}
