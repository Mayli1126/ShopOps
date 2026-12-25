package com.shopops.aftersales.repository;

import com.shopops.aftersales.repository.ReturnOrderRows.ReturnOrderRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public class ReturnOrderRepository {
    private static final String COLUMNS =
            "id, refund_id, store_id, order_id, tracking_no, status, shipped_at, received_at, "
                    + "inspection_result, inspected_by, inspected_at, notes, version, created_at, "
                    + "updated_at";
    private static final RowMapper<ReturnOrderRow> MAPPER = (rs, rowNum) -> new ReturnOrderRow(
            rs.getString("id"),
            rs.getString("refund_id"),
            rs.getString("store_id"),
            rs.getString("order_id"),
            rs.getString("tracking_no"),
            rs.getString("status"),
            local(rs.getTimestamp("shipped_at")),
            local(rs.getTimestamp("received_at")),
            rs.getString("inspection_result"),
            rs.getString("inspected_by"),
            local(rs.getTimestamp("inspected_at")),
            rs.getString("notes"),
            rs.getLong("version"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public ReturnOrderRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(ReturnOrderRow row) {
        jdbcTemplate.update(
                "INSERT INTO return_orders (id, refund_id, store_id, order_id, tracking_no, status, "
                        + "shipped_at, received_at, inspection_result, inspected_by, inspected_at, "
                        + "notes, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.refundId(), row.storeId(), row.orderId(), row.trackingNo(),
                row.status(), ts(row.shippedAt()), ts(row.receivedAt()), row.inspectionResult(),
                row.inspectedBy(), ts(row.inspectedAt()), row.notes(), row.version(),
                ts(row.createdAt()), ts(row.updatedAt()));
    }

    public Optional<ReturnOrderRow> findByRefundId(String refundId) {
        return queryOne("SELECT " + COLUMNS + " FROM return_orders WHERE refund_id = ?", refundId);
    }

    public Optional<ReturnOrderRow> findByRefundIdForUpdate(String refundId) {
        return queryOne("SELECT " + COLUMNS + " FROM return_orders WHERE refund_id = ? FOR UPDATE",
                refundId);
    }

    public int markInTransit(String id, long expectedVersion, String trackingNo,
                             LocalDateTime shippedAt, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE return_orders SET status = 'IN_TRANSIT', tracking_no = ?, shipped_at = ?, "
                        + "version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = 'CREATED' AND version = ?",
                trackingNo, ts(shippedAt), ts(now), id, expectedVersion);
    }

    public int markInspecting(String id, long expectedVersion, LocalDateTime receivedAt,
                              LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE return_orders SET status = 'INSPECTING', received_at = ?, "
                        + "version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status IN ('CREATED','IN_TRANSIT') AND version = ?",
                ts(receivedAt), ts(now), id, expectedVersion);
    }

    public int markInspected(String id, long expectedVersion, String result, String inspectedBy,
                             String notes, LocalDateTime inspectedAt, LocalDateTime now) {
        String status = "PASS".equals(result) ? "PASSED" : "FAILED";
        return jdbcTemplate.update(
                "UPDATE return_orders SET status = ?, inspection_result = ?, inspected_by = ?, "
                        + "inspected_at = ?, notes = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = 'INSPECTING' AND version = ?",
                status, result, inspectedBy, ts(inspectedAt), notes, ts(now), id, expectedVersion);
    }

    public int markCancelled(String id, long expectedVersion, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE return_orders SET status = 'CANCELLED', version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = 'CREATED' AND version = ?",
                ts(now), id, expectedVersion);
    }

    private Optional<ReturnOrderRow> queryOne(String sql, Object... args) {
        return jdbcTemplate.query(sql, MAPPER, args).stream().findFirst();
    }

    private static Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
