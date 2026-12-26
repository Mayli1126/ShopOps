package com.shopops.ad.repository;

import com.shopops.ad.repository.AdRows.AdCampaignRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class AdCampaignRepository {
    private static final String COLUMNS =
            "id, store_id, product_id, name, status, budget_cents, target_roas, start_at, end_at, "
                    + "approval_id, version, created_at, updated_at";
    private static final RowMapper<AdCampaignRow> MAPPER = (rs, rowNum) -> new AdCampaignRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("product_id"),
            rs.getString("name"),
            rs.getString("status"),
            rs.getLong("budget_cents"),
            rs.getBigDecimal("target_roas"),
            local(rs.getTimestamp("start_at")),
            local(rs.getTimestamp("end_at")),
            rs.getString("approval_id"),
            rs.getLong("version"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public AdCampaignRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(String id, String storeId, String productId, String name, long budgetCents,
                       BigDecimal targetRoas, LocalDateTime startAt, LocalDateTime endAt,
                       LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO ad_campaigns (id, store_id, product_id, name, status, budget_cents, "
                        + "target_roas, start_at, end_at, approval_id, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 'DRAFT', ?, ?, ?, ?, NULL, 0, ?, ?)",
                id, storeId, productId, name, budgetCents, targetRoas,
                Timestamp.valueOf(startAt), endAt == null ? null : Timestamp.valueOf(endAt),
                ts, ts);
    }

    public Optional<AdCampaignRow> findById(String id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM ad_campaigns WHERE id = ?",
                MAPPER, id).stream().findFirst();
    }

    public Optional<AdCampaignRow> findByIdForUpdate(String id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM ad_campaigns WHERE id = ? FOR UPDATE",
                MAPPER, id).stream().findFirst();
    }

    public long count(String storeId, String status, String productId) {
        Filter filter = filter(storeId, status, productId);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ad_campaigns WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    public List<AdCampaignRow> list(String storeId, String status, String productId, String sort,
                                    int limit, long offset) {
        Filter filter = filter(storeId, status, productId);
        String order = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC" : "ORDER BY created_at DESC, id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM ad_campaigns WHERE " + filter.where() + " " + order
                        + " LIMIT ? OFFSET ?", MAPPER, args.toArray());
    }

    public List<AdCampaignRow> listAll(String storeId) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM ad_campaigns WHERE store_id = ? "
                + "ORDER BY id ASC", MAPPER, storeId);
    }

    public int updateStatus(String id, long expectedVersion, String newStatus, String approvalId,
                            LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE ad_campaigns SET status = ?, approval_id = ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND version = ?",
                newStatus, approvalId, Timestamp.valueOf(now), id, expectedVersion);
    }

    public int updateBudget(String id, long expectedVersion, long newBudgetCents,
                            String approvalId, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE ad_campaigns SET budget_cents = ?, approval_id = ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND version = ?",
                newBudgetCents, approvalId, Timestamp.valueOf(now), id, expectedVersion);
    }

    public int updateTargetRoas(String id, long expectedVersion, BigDecimal targetRoas,
                                LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE ad_campaigns SET target_roas = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ?",
                targetRoas, Timestamp.valueOf(now), id, expectedVersion);
    }

    private static Filter filter(String storeId, String status, String productId) {
        StringBuilder where = new StringBuilder("store_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status);
        }
        if (productId != null) {
            where.append(" AND product_id = ?");
            args.add(productId);
        }
        return new Filter(where.toString(), args);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private record Filter(String where, List<Object> args) {
    }
}
