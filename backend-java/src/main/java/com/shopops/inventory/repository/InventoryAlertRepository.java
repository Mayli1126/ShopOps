package com.shopops.inventory.repository;

import com.shopops.inventory.repository.InventoryRows.AlertRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class InventoryAlertRepository {
    private static final String COLUMNS =
            "id, store_id, sku_id, alert_type, status, severity, evidence_json, active_key, "
                    + "opened_at, acknowledged_at, closed_at, close_reason, created_at, updated_at";
    private static final RowMapper<AlertRow> MAPPER = (rs, rowNum) -> new AlertRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("sku_id"),
            rs.getString("alert_type"),
            rs.getString("status"),
            rs.getString("severity"),
            rs.getString("evidence_json"),
            rs.getString("active_key"),
            local(rs.getTimestamp("opened_at")),
            local(rs.getTimestamp("acknowledged_at")),
            local(rs.getTimestamp("closed_at")),
            rs.getString("close_reason"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public InventoryAlertRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<AlertRow> findById(String id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM inventory_alerts WHERE id = ?",
                MAPPER, id).stream().findFirst();
    }

    public Optional<AlertRow> findByIdForUpdate(String id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM inventory_alerts WHERE id = ? FOR UPDATE",
                MAPPER, id).stream().findFirst();
    }

    public Optional<AlertRow> findByActiveKey(String activeKey) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM inventory_alerts WHERE active_key = ?",
                MAPPER, activeKey).stream().findFirst();
    }

    public List<AlertRow> listActiveByStore(String storeId) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM inventory_alerts WHERE store_id = ? "
                        + "AND status IN ('OPEN','ACKNOWLEDGED') ORDER BY sku_id ASC, alert_type ASC",
                MAPPER, storeId);
    }

    public List<AlertRow> listActiveBySku(String storeId, String skuId) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM inventory_alerts WHERE store_id = ? AND sku_id = ? "
                        + "AND status IN ('OPEN','ACKNOWLEDGED') ORDER BY opened_at ASC, id ASC",
                MAPPER, storeId, skuId);
    }

    public void insert(AlertRow row) {
        jdbcTemplate.update(
                "INSERT INTO inventory_alerts (id, store_id, sku_id, alert_type, status, severity, "
                        + "evidence_json, active_key, opened_at, acknowledged_at, closed_at, close_reason, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.storeId(), row.skuId(), row.alertType(), row.status(),
                row.severity(), row.evidenceJson(), row.activeKey(), ts(row.openedAt()),
                ts(row.acknowledgedAt()), ts(row.closedAt()), row.closeReason(), ts(row.createdAt()),
                ts(row.updatedAt()));
    }

    public int updateEvidence(String id, String severity, String evidenceJson, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE inventory_alerts SET severity = ?, evidence_json = ?, updated_at = ? "
                        + "WHERE id = ? AND status IN ('OPEN','ACKNOWLEDGED')",
                severity, evidenceJson, ts(now), id);
    }

    public int acknowledge(String id, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE inventory_alerts SET status = 'ACKNOWLEDGED', acknowledged_at = ?, updated_at = ? "
                        + "WHERE id = ? AND status = 'OPEN'",
                ts(now), ts(now), id);
    }

    public int close(String id, String reason, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE inventory_alerts SET status = 'CLOSED', closed_at = ?, close_reason = ?, "
                        + "active_key = NULL, updated_at = ? "
                        + "WHERE id = ? AND status IN ('OPEN','ACKNOWLEDGED')",
                ts(now), reason, ts(now), id);
    }

    public long count(String storeId, String status, String alertType, String skuId) {
        Filter filter = filter(storeId, status, alertType, skuId);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory_alerts WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    public List<AlertRow> list(String storeId, String status, String alertType, String skuId,
                               String sort, int limit, long offset) {
        Filter filter = filter(storeId, status, alertType, skuId);
        String order = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC" : "ORDER BY created_at DESC, id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM inventory_alerts WHERE " + filter.where() + " "
                        + order + " LIMIT ? OFFSET ?", MAPPER, args.toArray());
    }

    private static Filter filter(String storeId, String status, String alertType, String skuId) {
        StringBuilder where = new StringBuilder("store_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status);
        }
        if (alertType != null) {
            where.append(" AND alert_type = ?");
            args.add(alertType);
        }
        if (skuId != null) {
            where.append(" AND sku_id = ?");
            args.add(skuId);
        }
        return new Filter(where.toString(), args);
    }

    private static Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private record Filter(String where, List<Object> args) {
    }
}
