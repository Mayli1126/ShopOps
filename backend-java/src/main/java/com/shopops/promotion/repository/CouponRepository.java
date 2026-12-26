package com.shopops.promotion.repository;

import com.shopops.promotion.repository.PromotionRows.CouponRow;
import com.shopops.promotion.repository.PromotionRows.CouponUsageRow;
import com.shopops.promotion.repository.PromotionRows.UserCouponRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class CouponRepository {
    private static final String COUPON_COLUMNS =
            "id, store_id, name, coupon_type, threshold_cents, discount_amount_cents, "
                    + "discount_rate_bps, max_discount_cents, scope_type, scope_ids_json, "
                    + "total_quantity, claimed_quantity, per_user_limit, claim_start_at, "
                    + "claim_end_at, use_start_at, use_end_at, status, approval_id, version, "
                    + "created_by, created_at, updated_at";
    private static final String USER_COUPON_COLUMNS =
            "id, store_id, coupon_id, user_id, claim_no, status, claimed_at, locked_order_id, "
                    + "used_order_id, used_at, expire_at, version";
    private static final String USAGE_COLUMNS =
            "id, store_id, user_coupon_id, order_id, status, discount_cents, idempotency_key";

    private static final RowMapper<CouponRow> COUPON_MAPPER = (rs, rowNum) -> new CouponRow(
            rs.getString("id"), rs.getString("store_id"), rs.getString("name"),
            rs.getString("coupon_type"), rs.getLong("threshold_cents"),
            rs.getLong("discount_amount_cents"), rs.getInt("discount_rate_bps"),
            rs.getObject("max_discount_cents") == null ? null : rs.getLong("max_discount_cents"),
            rs.getString("scope_type"), rs.getString("scope_ids_json"),
            rs.getInt("total_quantity"), rs.getInt("claimed_quantity"),
            rs.getInt("per_user_limit"), local(rs.getTimestamp("claim_start_at")),
            local(rs.getTimestamp("claim_end_at")), local(rs.getTimestamp("use_start_at")),
            local(rs.getTimestamp("use_end_at")), rs.getString("status"),
            rs.getString("approval_id"), rs.getLong("version"), rs.getString("created_by"),
            local(rs.getTimestamp("created_at")), local(rs.getTimestamp("updated_at")));

    private static final RowMapper<UserCouponRow> USER_COUPON_MAPPER = (rs, rowNum) ->
            new UserCouponRow(
                    rs.getString("id"), rs.getString("store_id"), rs.getString("coupon_id"),
                    rs.getString("user_id"), rs.getInt("claim_no"), rs.getString("status"),
                    local(rs.getTimestamp("claimed_at")), rs.getString("locked_order_id"),
                    rs.getString("used_order_id"), local(rs.getTimestamp("used_at")),
                    local(rs.getTimestamp("expire_at")), rs.getLong("version"));

    private static final RowMapper<CouponUsageRow> USAGE_MAPPER = (rs, rowNum) ->
            new CouponUsageRow(
                    rs.getString("id"), rs.getString("store_id"), rs.getString("user_coupon_id"),
                    rs.getString("order_id"), rs.getString("status"),
                    rs.getLong("discount_cents"), rs.getString("idempotency_key"));

    private final JdbcTemplate jdbcTemplate;

    public CouponRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insertCoupon(CouponRow row) {
        jdbcTemplate.update(
                "INSERT INTO coupons (id, store_id, name, coupon_type, threshold_cents, "
                        + "discount_amount_cents, discount_rate_bps, max_discount_cents, scope_type, "
                        + "scope_ids_json, total_quantity, claimed_quantity, per_user_limit, "
                        + "claim_start_at, claim_end_at, use_start_at, use_end_at, status, "
                        + "approval_id, version, created_by, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.storeId(), row.name(), row.couponType(), row.thresholdCents(),
                row.discountAmountCents(), row.discountRateBps(), row.maxDiscountCents(),
                row.scopeType(), row.scopeIdsJson(), row.totalQuantity(), row.claimedQuantity(),
                row.perUserLimit(), ts(row.claimStartAt()), ts(row.claimEndAt()),
                ts(row.useStartAt()), ts(row.useEndAt()), row.status(), row.approvalId(),
                row.version(), row.createdBy(), ts(row.createdAt()), ts(row.updatedAt()));
    }

    public Optional<CouponRow> findById(String id) {
        return jdbcTemplate.query(
                "SELECT " + COUPON_COLUMNS + " FROM coupons WHERE id = ?",
                COUPON_MAPPER, id).stream().findFirst();
    }

    public Optional<CouponRow> findByIdForUpdate(String id) {
        return jdbcTemplate.query(
                "SELECT " + COUPON_COLUMNS + " FROM coupons WHERE id = ? FOR UPDATE",
                COUPON_MAPPER, id).stream().findFirst();
    }

    public long count(String storeId, String status) {
        Filter filter = filter(storeId, status);
        Long value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM coupons WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return value == null ? 0L : value;
    }

    public List<CouponRow> list(String storeId, String status, String sort, int limit, long offset) {
        Filter filter = filter(storeId, status);
        String order = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC" : "ORDER BY created_at DESC, id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + COUPON_COLUMNS + " FROM coupons WHERE " + filter.where() + " "
                        + order + " LIMIT ? OFFSET ?", COUPON_MAPPER, args.toArray());
    }

    public long countMallClaimable(String storeId, LocalDateTime now) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM coupons WHERE store_id = ? AND status = 'ACTIVE' "
                        + "AND claim_start_at <= ? AND claim_end_at >= ? "
                        + "AND use_end_at > ? AND claimed_quantity < total_quantity",
                Long.class, storeId, ts(now), ts(now), ts(now));
        return value == null ? 0L : value;
    }

    public List<CouponRow> listMallClaimable(String storeId, LocalDateTime now, String sort,
                                             int limit, long offset) {
        String order = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC" : "ORDER BY created_at DESC, id ASC";
        return jdbcTemplate.query(
                "SELECT " + COUPON_COLUMNS + " FROM coupons WHERE store_id = ? "
                        + "AND status = 'ACTIVE' AND claim_start_at <= ? AND claim_end_at >= ? "
                        + "AND use_end_at > ? AND claimed_quantity < total_quantity " + order
                        + " LIMIT ? OFFSET ?",
                COUPON_MAPPER, storeId, ts(now), ts(now), ts(now), limit, offset);
    }

    public int updateCouponTerms(String id, long expectedVersion, String name,
                                 long thresholdCents, long discountAmountCents,
                                 int discountRateBps, int totalQuantity, int perUserLimit,
                                 LocalDateTime claimStartAt, LocalDateTime claimEndAt,
                                 LocalDateTime useStartAt, LocalDateTime useEndAt,
                                 LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE coupons SET name = ?, threshold_cents = ?, discount_amount_cents = ?, "
                        + "discount_rate_bps = ?, total_quantity = ?, per_user_limit = ?, "
                        + "claim_start_at = ?, claim_end_at = ?, use_start_at = ?, use_end_at = ?, "
                        + "status = 'DRAFT', approval_id = NULL, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ? AND status IN ('DRAFT','REJECTED')",
                name, thresholdCents, discountAmountCents, discountRateBps, totalQuantity,
                perUserLimit, ts(claimStartAt), ts(claimEndAt), ts(useStartAt), ts(useEndAt),
                ts(now), id, expectedVersion);
    }

    public int updateStatus(String id, long expectedVersion, String fromStatus, String toStatus,
                            String approvalId, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE coupons SET status = ?, approval_id = COALESCE(?, approval_id), "
                        + "version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ? AND status = ?",
                toStatus, approvalId, ts(now), id, expectedVersion, fromStatus);
    }

    public int incrementTotalQuantity(String id, long expectedVersion, int fromTotal,
                                      int delta, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE coupons SET total_quantity = total_quantity + ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND version = ? AND total_quantity = ? "
                        + "AND status IN ('ACTIVE','PAUSED')",
                delta, ts(now), id, expectedVersion, fromTotal);
    }

    public int claimOne(String id, long expectedVersion, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE coupons SET claimed_quantity = claimed_quantity + 1, "
                        + "version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ? AND status = 'ACTIVE' "
                        + "AND claimed_quantity < total_quantity",
                ts(now), id, expectedVersion);
    }

    public int maxClaimNo(String couponId, String userId) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(claim_no), 0) FROM user_coupons WHERE coupon_id = ? AND user_id = ?",
                Integer.class, couponId, userId);
        return value == null ? 0 : value;
    }

    public int countCumulativeClaims(String couponId, String userId) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_coupons WHERE coupon_id = ? AND user_id = ? "
                        + "AND status IN ('UNUSED','LOCKED','USED')",
                Integer.class, couponId, userId);
        return value == null ? 0 : value;
    }

    public void insertUserCoupon(UserCouponRow row) {
        jdbcTemplate.update(
                "INSERT INTO user_coupons (id, store_id, coupon_id, user_id, claim_no, status, "
                        + "claimed_at, locked_order_id, used_order_id, used_at, expire_at, version, "
                        + "created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(3), NOW(3))",
                row.id(), row.storeId(), row.couponId(), row.userId(), row.claimNo(),
                row.status(), ts(row.claimedAt()), row.lockedOrderId(), row.usedOrderId(),
                ts(row.usedAt()), ts(row.expireAt()), row.version());
    }

    public Optional<UserCouponRow> findUserCouponById(String id) {
        return jdbcTemplate.query(
                "SELECT " + USER_COUPON_COLUMNS + " FROM user_coupons WHERE id = ?",
                USER_COUPON_MAPPER, id).stream().findFirst();
    }

    public Optional<UserCouponRow> findUserCouponByIdForUpdate(String id) {
        return jdbcTemplate.query(
                "SELECT " + USER_COUPON_COLUMNS + " FROM user_coupons WHERE id = ? FOR UPDATE",
                USER_COUPON_MAPPER, id).stream().findFirst();
    }

    public Optional<UserCouponRow> findUserCouponByIdAndUser(String id, String userId,
                                                             String storeId) {
        return jdbcTemplate.query(
                "SELECT " + USER_COUPON_COLUMNS + " FROM user_coupons "
                        + "WHERE id = ? AND user_id = ? AND store_id = ?",
                USER_COUPON_MAPPER, id, userId, storeId).stream().findFirst();
    }

    public Optional<UserCouponRow> findUsableUserCouponForTemplate(String couponId, String userId,
                                                                   String storeId, LocalDateTime now) {
        return jdbcTemplate.query(
                "SELECT " + USER_COUPON_COLUMNS + " FROM user_coupons "
                        + "WHERE coupon_id = ? AND user_id = ? AND store_id = ? "
                        + "AND status = 'UNUSED' AND expire_at > ? "
                        + "ORDER BY expire_at ASC, id ASC LIMIT 1",
                USER_COUPON_MAPPER, couponId, userId, storeId, ts(now)).stream().findFirst();
    }

    public int expireUserCoupon(String id, long expectedVersion, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE user_coupons SET status = 'EXPIRED', version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ? AND status = 'UNUSED' AND expire_at <= ?",
                ts(now), id, expectedVersion, ts(now));
    }

    public int expireUnusedForUser(String userId, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE user_coupons SET status = 'EXPIRED', version = version + 1, updated_at = ? "
                        + "WHERE user_id = ? AND status = 'UNUSED' AND expire_at <= ?",
                ts(now), userId, ts(now));
    }

    public int expireUnusedForCouponUser(String couponId, String userId, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE user_coupons SET status = 'EXPIRED', version = version + 1, updated_at = ? "
                        + "WHERE coupon_id = ? AND user_id = ? AND status = 'UNUSED' AND expire_at <= ?",
                ts(now), couponId, userId, ts(now));
    }

    public int lockUserCoupon(String id, long expectedVersion, String orderId, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE user_coupons SET status = 'LOCKED', locked_order_id = ?, "
                        + "version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ? AND status = 'UNUSED' AND expire_at > ?",
                orderId, ts(now), id, expectedVersion, ts(now));
    }

    public int markUserCouponUsed(String id, long expectedVersion, String orderId,
                                  LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE user_coupons SET status = 'USED', used_order_id = ?, used_at = ?, "
                        + "version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ? AND status = 'LOCKED'",
                orderId, ts(now), ts(now), id, expectedVersion);
    }

    public int releaseLockedUserCoupon(String id, long expectedVersion, boolean expired,
                                       LocalDateTime now) {
        if (expired) {
            return jdbcTemplate.update(
                    "UPDATE user_coupons SET status = 'EXPIRED', locked_order_id = NULL, "
                            + "version = version + 1, updated_at = ? "
                            + "WHERE id = ? AND version = ? AND status = 'LOCKED'",
                    ts(now), id, expectedVersion);
        }
        return jdbcTemplate.update(
                "UPDATE user_coupons SET status = 'UNUSED', locked_order_id = NULL, "
                        + "version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ? AND status = 'LOCKED'",
                ts(now), id, expectedVersion);
    }

    public int returnUsedUserCoupon(String id, long expectedVersion, boolean expired,
                                    LocalDateTime now) {
        if (expired) {
            return jdbcTemplate.update(
                    "UPDATE user_coupons SET status = 'EXPIRED', used_order_id = NULL, used_at = NULL, "
                            + "version = version + 1, updated_at = ? "
                            + "WHERE id = ? AND version = ? AND status = 'USED'",
                    ts(now), id, expectedVersion);
        }
        return jdbcTemplate.update(
                "UPDATE user_coupons SET status = 'UNUSED', used_order_id = NULL, used_at = NULL, "
                        + "version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ? AND status = 'USED'",
                ts(now), id, expectedVersion);
    }

    public long countUserCoupons(String userId, String status) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM user_coupons WHERE user_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(userId);
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        Long value = jdbcTemplate.queryForObject(sql.toString(), Long.class, args.toArray());
        return value == null ? 0L : value;
    }

    public List<UserCouponRow> listUserCoupons(String userId, String status, String sort,
                                               int limit, long offset) {
        StringBuilder sql = new StringBuilder("SELECT " + USER_COUPON_COLUMNS
                + " FROM user_coupons WHERE user_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(userId);
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        sql.append("created_at".equals(sort)
                ? " ORDER BY created_at ASC, id ASC" : " ORDER BY created_at DESC, id ASC");
        sql.append(" LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(sql.toString(), USER_COUPON_MAPPER, args.toArray());
    }

    public List<UserCouponRow> listUserCouponsByCoupon(String couponId) {
        return jdbcTemplate.query(
                "SELECT " + USER_COUPON_COLUMNS + " FROM user_coupons WHERE coupon_id = ? "
                        + "ORDER BY claimed_at DESC, id ASC", USER_COUPON_MAPPER, couponId);
    }

    public long countUserCouponsByCoupon(String couponId, String status) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_coupons WHERE coupon_id = ? AND status = ?",
                Long.class, couponId, status);
        return value == null ? 0L : value;
    }

    public long sumDiscountByCoupon(String couponId, List<String> usageStatuses) {
        if (usageStatuses == null || usageStatuses.isEmpty()) {
            return 0L;
        }
        String placeholders = String.join(",", usageStatuses.stream().map(s -> "?").toList());
        List<Object> args = new ArrayList<>();
        args.add(couponId);
        args.addAll(usageStatuses);
        Long value = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(us.discount_cents), 0) FROM coupon_usages us "
                        + "JOIN coupons c ON c.id = (SELECT coupon_id FROM user_coupons WHERE id = us.user_coupon_id) "
                        + "WHERE c.id = ? AND us.status IN (" + placeholders + ")",
                Long.class, args.toArray());
        return value == null ? 0L : value;
    }

    public void insertUsage(CouponUsageRow row) {
        jdbcTemplate.update(
                "INSERT INTO coupon_usages (id, store_id, user_coupon_id, order_id, status, "
                        + "discount_cents, idempotency_key, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, NOW(3), NOW(3))",
                row.id(), row.storeId(), row.userCouponId(), row.orderId(), row.status(),
                row.discountCents(), row.idempotencyKey());
    }

    public Optional<CouponUsageRow> findUsageByOrderId(String orderId) {
        return jdbcTemplate.query(
                "SELECT " + USAGE_COLUMNS + " FROM coupon_usages WHERE order_id = ?",
                USAGE_MAPPER, orderId).stream().findFirst();
    }

    public int updateUsageStatus(String id, String fromStatus, String toStatus,
                                 LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE coupon_usages SET status = ?, updated_at = ? WHERE id = ? AND status = ?",
                toStatus, ts(now), id, fromStatus);
    }

    public List<UserCouponRow> listByCouponForExpiry(String couponId) {
        return listUserCouponsByCoupon(couponId);
    }

    private static Filter filter(String storeId, String status) {
        StringBuilder where = new StringBuilder("store_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status);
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
