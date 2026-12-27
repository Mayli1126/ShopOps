package com.shopops.ad.repository;

import com.shopops.ad.repository.AdRows.AdFindingRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class AdFindingRepository {
    private static final String COLUMNS =
            "id, store_id, campaign_id, anomaly_type, stat_date, severity, evidence_json, status, "
                    + "active_key, version, created_at, updated_at";
    private static final RowMapper<AdFindingRow> MAPPER = (rs, rowNum) -> new AdFindingRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("campaign_id"),
            rs.getString("anomaly_type"),
            rs.getDate("stat_date").toLocalDate(),
            rs.getString("severity"),
            rs.getString("evidence_json"),
            rs.getString("status"),
            rs.getString("active_key"),
            rs.getLong("version"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public AdFindingRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<AdFindingRow> findById(String id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM ad_anomaly_findings WHERE id = ?",
                MAPPER, id).stream().findFirst();
    }

    public Optional<AdFindingRow> findByActiveKey(String activeKey) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM ad_anomaly_findings "
                + "WHERE active_key = ?", MAPPER, activeKey).stream().findFirst();
    }

    public void insert(String id, String storeId, String campaignId, String anomalyType,
                       LocalDate statDate, String severity, String evidenceJson, String activeKey,
                       LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO ad_anomaly_findings (id, store_id, campaign_id, anomaly_type, "
                        + "stat_date, severity, evidence_json, status, active_key, version, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, 0, ?, ?)",
                id, storeId, campaignId, anomalyType, Date.valueOf(statDate), severity,
                evidenceJson, activeKey, ts, ts);
    }

    public int updateExisting(String id, LocalDate statDate, String severity, String evidenceJson,
                              LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE ad_anomaly_findings SET stat_date = ?, severity = ?, evidence_json = ?, "
                        + "version = version + 1, updated_at = ? WHERE id = ?",
                Date.valueOf(statDate), severity, evidenceJson, Timestamp.valueOf(now), id);
    }

    public long count(String storeId, String campaignId, String status, String anomalyType) {
        Filter filter = filter(storeId, campaignId, status, anomalyType);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ad_anomaly_findings WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    public List<AdFindingRow> list(String storeId, String campaignId, String status,
                                   String anomalyType, String sort, int limit, long offset) {
        Filter filter = filter(storeId, campaignId, status, anomalyType);
        String order = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC" : "ORDER BY created_at DESC, id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM ad_anomaly_findings WHERE " + filter.where() + " "
                        + order + " LIMIT ? OFFSET ?", MAPPER, args.toArray());
    }

    public List<AdFindingRow> listByCampaign(String storeId, String campaignId) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM ad_anomaly_findings WHERE store_id = ? "
                        + "AND campaign_id = ? ORDER BY created_at DESC, id ASC",
                MAPPER, storeId, campaignId);
    }

    private static Filter filter(String storeId, String campaignId, String status,
                                 String anomalyType) {
        StringBuilder where = new StringBuilder("store_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        if (campaignId != null) {
            where.append(" AND campaign_id = ?");
            args.add(campaignId);
        }
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status);
        }
        if (anomalyType != null) {
            where.append(" AND anomaly_type = ?");
            args.add(anomalyType);
        }
        return new Filter(where.toString(), args);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private record Filter(String where, List<Object> args) {
    }
}
