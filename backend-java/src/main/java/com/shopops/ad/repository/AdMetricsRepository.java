package com.shopops.ad.repository;

import com.shopops.ad.repository.AdRows.AdMetricRow;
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
public class AdMetricsRepository {
    private static final String COLUMNS =
            "m.id, m.store_id, m.campaign_id, m.stat_date, m.impressions, m.clicks, m.spend_cents, "
                    + "m.conversions, m.revenue_cents, m.import_batch_id, m.created_at, m.updated_at";
    private static final RowMapper<AdMetricRow> MAPPER = (rs, rowNum) -> new AdMetricRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("campaign_id"),
            rs.getDate("stat_date").toLocalDate(),
            rs.getLong("impressions"),
            rs.getLong("clicks"),
            rs.getLong("spend_cents"),
            rs.getLong("conversions"),
            rs.getLong("revenue_cents"),
            rs.getString("import_batch_id"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public AdMetricsRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<AdMetricRow> findByCampaignAndDate(String campaignId, LocalDate statDate) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM ad_metrics_daily m WHERE m.campaign_id = ? AND m.stat_date = ?",
                MAPPER, campaignId, Date.valueOf(statDate)).stream().findFirst();
    }

    public Optional<AdMetricRow> findByCampaignAndDateForUpdate(String campaignId, LocalDate statDate) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM ad_metrics_daily m WHERE m.campaign_id = ? AND m.stat_date = ? "
                        + "FOR UPDATE",
                MAPPER, campaignId, Date.valueOf(statDate)).stream().findFirst();
    }

    public void insert(String id, String storeId, String campaignId, LocalDate statDate,
                       long impressions, long clicks, long spendCents, long conversions,
                       long revenueCents, String importBatchId, LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO ad_metrics_daily (id, store_id, campaign_id, stat_date, impressions, "
                        + "clicks, spend_cents, conversions, revenue_cents, import_batch_id, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, storeId, campaignId, Date.valueOf(statDate), impressions, clicks, spendCents,
                conversions, revenueCents, importBatchId, ts, ts);
    }

    public int overwrite(String id, long impressions, long clicks, long spendCents,
                         long conversions, long revenueCents, String importBatchId,
                         LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE ad_metrics_daily SET impressions = ?, clicks = ?, spend_cents = ?, "
                        + "conversions = ?, revenue_cents = ?, import_batch_id = ?, updated_at = ? "
                        + "WHERE id = ?",
                impressions, clicks, spendCents, conversions, revenueCents, importBatchId,
                Timestamp.valueOf(now), id);
    }

    public List<AdMetricRow> list(String storeId, LocalDate from, LocalDate to, String campaignId,
                                  String productId) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM ad_metrics_daily m "
                + "JOIN ad_campaigns c ON c.id = m.campaign_id AND c.store_id = m.store_id "
                + "WHERE m.store_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        if (from != null) {
            sql.append(" AND m.stat_date >= ?");
            args.add(Date.valueOf(from));
        }
        if (to != null) {
            sql.append(" AND m.stat_date <= ?");
            args.add(Date.valueOf(to));
        }
        if (campaignId != null) {
            sql.append(" AND m.campaign_id = ?");
            args.add(campaignId);
        }
        if (productId != null) {
            sql.append(" AND c.product_id = ?");
            args.add(productId);
        }
        sql.append(" ORDER BY m.stat_date ASC, m.campaign_id ASC");
        return jdbcTemplate.query(sql.toString(), MAPPER, args.toArray());
    }

    public List<AdMetricRow> listByCampaign(String storeId, String campaignId) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM ad_metrics_daily m WHERE m.store_id = ? "
                        + "AND m.campaign_id = ? ORDER BY m.stat_date ASC, m.id ASC",
                MAPPER, storeId, campaignId);
    }

    public List<AdMetricRow> listByCampaignBefore(String storeId, String campaignId,
                                                  LocalDate before, int limitDays) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM ad_metrics_daily m WHERE m.store_id = ? "
                        + "AND m.campaign_id = ? AND m.stat_date < ? "
                        + "ORDER BY m.stat_date DESC LIMIT ?",
                MAPPER, storeId, campaignId, Date.valueOf(before), limitDays);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
