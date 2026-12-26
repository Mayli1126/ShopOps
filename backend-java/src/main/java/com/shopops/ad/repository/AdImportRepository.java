package com.shopops.ad.repository;

import com.shopops.ad.repository.AdRows.AdImportBatchRow;
import com.shopops.ad.repository.AdRows.AdImportErrorRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class AdImportRepository {
    private static final String BATCH_COLUMNS =
            "id, store_id, file_name, file_sha256, import_mode, status, total_rows, applied_rows, "
                    + "skipped_rows, error_rows, storage_path, created_by, finished_at, created_at, updated_at";
    private static final RowMapper<AdImportBatchRow> BATCH_MAPPER = (rs, rowNum) ->
            new AdImportBatchRow(
                    rs.getString("id"),
                    rs.getString("store_id"),
                    rs.getString("file_name"),
                    rs.getString("file_sha256"),
                    rs.getString("import_mode"),
                    rs.getString("status"),
                    rs.getInt("total_rows"),
                    rs.getInt("applied_rows"),
                    rs.getInt("skipped_rows"),
                    rs.getInt("error_rows"),
                    rs.getString("storage_path"),
                    rs.getString("created_by"),
                    local(rs.getTimestamp("finished_at")),
                    local(rs.getTimestamp("created_at")),
                    local(rs.getTimestamp("updated_at")));
    private static final RowMapper<AdImportErrorRow> ERROR_MAPPER = (rs, rowNum) ->
            new AdImportErrorRow(
                    rs.getString("id"),
                    rs.getString("store_id"),
                    rs.getString("batch_id"),
                    rs.getInt("row_no"),
                    rs.getString("error_code"),
                    rs.getString("message"),
                    rs.getString("raw_row_json"),
                    local(rs.getTimestamp("created_at")));

    private final JdbcTemplate jdbcTemplate;

    public AdImportRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insertBatch(String id, String storeId, String fileName, String fileSha256,
                            String importMode, String status, int totalRows, int appliedRows,
                            int skippedRows, int errorRows, String storagePath, String createdBy,
                            LocalDateTime finishedAt, LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO ad_import_batches (id, store_id, file_name, file_sha256, import_mode, "
                        + "status, total_rows, applied_rows, skipped_rows, error_rows, storage_path, "
                        + "created_by, finished_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, storeId, fileName, fileSha256, importMode, status, totalRows, appliedRows,
                skippedRows, errorRows, storagePath, createdBy,
                finishedAt == null ? null : Timestamp.valueOf(finishedAt), ts, ts);
    }

    public Optional<AdImportBatchRow> findById(String id) {
        return jdbcTemplate.query(
                "SELECT " + BATCH_COLUMNS + " FROM ad_import_batches WHERE id = ?",
                BATCH_MAPPER, id).stream().findFirst();
    }

    public Optional<AdImportBatchRow> findByIdForUpdate(String id) {
        return jdbcTemplate.query(
                "SELECT " + BATCH_COLUMNS + " FROM ad_import_batches WHERE id = ? FOR UPDATE",
                BATCH_MAPPER, id).stream().findFirst();
    }

    public Optional<AdImportBatchRow> findByStoreShaMode(String storeId, String fileSha256,
                                                         String importMode) {
        return jdbcTemplate.query(
                "SELECT " + BATCH_COLUMNS + " FROM ad_import_batches WHERE store_id = ? "
                        + "AND file_sha256 = ? AND import_mode = ?",
                BATCH_MAPPER, storeId, fileSha256, importMode).stream().findFirst();
    }

    public long count(String storeId, String status) {
        StringBuilder where = new StringBuilder("store_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status);
        }
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ad_import_batches WHERE " + where,
                Long.class, args.toArray());
        return count == null ? 0L : count;
    }

    public List<AdImportBatchRow> list(String storeId, String status, String sort, int limit,
                                       long offset) {
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        String where = "store_id = ?";
        if (status != null) {
            where += " AND status = ?";
            args.add(status);
        }
        String order = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC" : "ORDER BY created_at DESC, id ASC";
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + BATCH_COLUMNS + " FROM ad_import_batches WHERE " + where + " " + order
                        + " LIMIT ? OFFSET ?", BATCH_MAPPER, args.toArray());
    }

    public int updateStatus(String id, String status, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE ad_import_batches SET status = ?, updated_at = ? WHERE id = ?",
                status, Timestamp.valueOf(now), id);
    }

    public int updateResult(String id, String status, int appliedRows, int skippedRows,
                            int errorRows, LocalDateTime finishedAt, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE ad_import_batches SET status = ?, applied_rows = ?, skipped_rows = ?, "
                        + "error_rows = ?, finished_at = ?, updated_at = ? WHERE id = ?",
                status, appliedRows, skippedRows, errorRows,
                finishedAt == null ? null : Timestamp.valueOf(finishedAt),
                Timestamp.valueOf(now), id);
    }

    public void insertError(String id, String storeId, String batchId, int rowNo,
                            String errorCode, String message, String rawRowJson,
                            LocalDateTime now) {
        jdbcTemplate.update(
                "INSERT INTO ad_import_errors (id, store_id, batch_id, row_no, error_code, message, "
                        + "raw_row_json, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, storeId, batchId, rowNo, errorCode, message, rawRowJson,
                Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    public List<AdImportErrorRow> listErrors(String batchId) {
        return jdbcTemplate.query(
                "SELECT id, store_id, batch_id, row_no, error_code, message, raw_row_json, created_at "
                        + "FROM ad_import_errors WHERE batch_id = ? ORDER BY row_no ASC, id ASC",
                ERROR_MAPPER, batchId);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
