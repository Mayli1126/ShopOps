package com.shopops.logistics.repository;

import com.shopops.logistics.repository.LogisticsRows.LogisticsEventRow;
import com.shopops.logistics.repository.LogisticsRows.LogisticsRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class LogisticsRepository {
    private static final String LOGISTICS_COLUMNS =
            "id, store_id, order_id, shipment_type, reshipment_id, tracking_no, carrier, status, "
                    + "shipped_at, delivered_at, version, created_at, updated_at";
    private static final String EVENT_COLUMNS =
            "id, store_id, logistics_id, event_code, description, event_time, external_event_id, "
                    + "created_at, updated_at";

    private static final RowMapper<LogisticsRow> LOGISTICS_MAPPER = (rs, rowNum) -> new LogisticsRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("order_id"),
            rs.getString("shipment_type"),
            rs.getString("reshipment_id"),
            rs.getString("tracking_no"),
            rs.getString("carrier"),
            rs.getString("status"),
            local(rs.getTimestamp("shipped_at")),
            local(rs.getTimestamp("delivered_at")),
            rs.getLong("version"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private static final RowMapper<LogisticsEventRow> EVENT_MAPPER = (rs, rowNum) -> new LogisticsEventRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("logistics_id"),
            rs.getString("event_code"),
            rs.getString("description"),
            local(rs.getTimestamp("event_time")),
            rs.getString("external_event_id"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public LogisticsRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insertLogistics(LogisticsRow row) {
        jdbcTemplate.update(
                "INSERT INTO logistics (id, store_id, order_id, shipment_type, reshipment_id, tracking_no, "
                        + "carrier, status, shipped_at, delivered_at, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.storeId(), row.orderId(), row.shipmentType(), row.reshipmentId(),
                row.trackingNo(), row.carrier(), row.status(), ts(row.shippedAt()),
                ts(row.deliveredAt()), row.version(), ts(row.createdAt()), ts(row.updatedAt()));
    }

    public Optional<LogisticsRow> findById(String id) {
        return queryOne("SELECT " + LOGISTICS_COLUMNS + " FROM logistics WHERE id = ?", id);
    }

    public Optional<LogisticsRow> findByIdForUpdate(String id) {
        return queryOne("SELECT " + LOGISTICS_COLUMNS + " FROM logistics WHERE id = ? FOR UPDATE", id);
    }

    public Optional<LogisticsRow> findOriginalByOrderId(String orderId) {
        return queryOne("SELECT " + LOGISTICS_COLUMNS + " FROM logistics "
                + "WHERE order_id = ? AND shipment_type = 'ORIGINAL' ORDER BY created_at ASC, id ASC LIMIT 1",
                orderId);
    }

    public Optional<LogisticsRow> findOriginalByOrderIdForUpdate(String orderId) {
        return queryOne("SELECT " + LOGISTICS_COLUMNS + " FROM logistics "
                + "WHERE order_id = ? AND shipment_type = 'ORIGINAL' ORDER BY created_at ASC, id ASC LIMIT 1 "
                + "FOR UPDATE", orderId);
    }

    public Optional<LogisticsRow> findByTrackingNo(String trackingNo) {
        return queryOne("SELECT " + LOGISTICS_COLUMNS + " FROM logistics WHERE tracking_no = ?", trackingNo);
    }

    public Optional<LogisticsRow> findByTrackingNoForUpdate(String trackingNo) {
        return queryOne("SELECT " + LOGISTICS_COLUMNS + " FROM logistics WHERE tracking_no = ? FOR UPDATE",
                trackingNo);
    }

    public int updateStatus(String id, long expectedVersion, String status, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE logistics SET status = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ?",
                status, ts(now), id, expectedVersion);
    }

    public int markDelivered(String id, long expectedVersion, LocalDateTime deliveredAt,
                             LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE logistics SET status = 'DELIVERED', delivered_at = ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND version = ?",
                ts(deliveredAt), ts(now), id, expectedVersion);
    }

    public void insertEvent(String storeId, String logisticsId, String eventCode, String description,
                            LocalDateTime eventTime, String externalEventId, LocalDateTime now) {
        jdbcTemplate.update(
                "INSERT INTO logistics_events (id, store_id, logistics_id, event_code, description, "
                        + "event_time, external_event_id, created_at, updated_at) "
                        + "VALUES (UUID(), ?, ?, ?, ?, ?, ?, ?, ?)",
                storeId, logisticsId, eventCode, description, ts(eventTime), externalEventId,
                ts(now), ts(now));
    }

    public void insertEventWithId(String id, String storeId, String logisticsId, String eventCode,
                                  String description, LocalDateTime eventTime, String externalEventId,
                                  LocalDateTime now) {
        jdbcTemplate.update(
                "INSERT INTO logistics_events (id, store_id, logistics_id, event_code, description, "
                        + "event_time, external_event_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, storeId, logisticsId, eventCode, description, ts(eventTime), externalEventId,
                ts(now), ts(now));
    }

    public Optional<LogisticsEventRow> findEventByExternalEventId(String externalEventId) {
        return jdbcTemplate.query(
                        "SELECT " + EVENT_COLUMNS + " FROM logistics_events WHERE external_event_id = ?",
                        EVENT_MAPPER, externalEventId)
                .stream().findFirst();
    }

    public List<LogisticsEventRow> listEventsByLogisticsId(String logisticsId) {
        return jdbcTemplate.query(
                "SELECT " + EVENT_COLUMNS + " FROM logistics_events WHERE logistics_id = ? "
                        + "ORDER BY event_time ASC, id ASC",
                EVENT_MAPPER, logisticsId);
    }

    public Optional<LogisticsEventRow> findLatestEventByLogisticsId(String logisticsId) {
        return jdbcTemplate.query(
                        "SELECT " + EVENT_COLUMNS + " FROM logistics_events WHERE logistics_id = ? "
                                + "ORDER BY event_time DESC, id DESC LIMIT 1",
                        EVENT_MAPPER, logisticsId)
                .stream().findFirst();
    }

    public List<LogisticsRow> findStallCandidates(int limit) {
        return jdbcTemplate.query(
                "SELECT l.id, l.store_id, l.order_id, l.shipment_type, l.reshipment_id, l.tracking_no, "
                        + "l.carrier, l.status, l.shipped_at, l.delivered_at, l.version, l.created_at, "
                        + "l.updated_at FROM logistics l JOIN orders o ON o.id = l.order_id "
                        + "WHERE o.status = 'SHIPPED' AND l.shipment_type = 'ORIGINAL' "
                        + "AND l.status NOT IN ('DELIVERED','STALLED','EXCEPTION') "
                        + "ORDER BY l.created_at ASC, l.id ASC LIMIT ?",
                LOGISTICS_MAPPER, limit);
    }

    private Optional<LogisticsRow> queryOne(String sql, Object... args) {
        return jdbcTemplate.query(sql, LOGISTICS_MAPPER, args).stream().findFirst();
    }

    private static Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
