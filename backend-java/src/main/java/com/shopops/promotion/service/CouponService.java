package com.shopops.promotion.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.promotion.dto.CouponCreateRequest;
import com.shopops.promotion.dto.CouponResponse;
import com.shopops.promotion.dto.CouponUpdateRequest;
import com.shopops.promotion.dto.UserCouponResponse;
import com.shopops.promotion.repository.CouponRepository;
import com.shopops.promotion.repository.PromotionRows.CouponRow;
import com.shopops.promotion.repository.PromotionRows.UserCouponRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** T18 coupon ops/mall CRUD, claim, my-coupons and statistics. */
@Service
public class CouponService {
    public static final Set<String> STATUSES = Set.of("DRAFT", "PENDING_REVIEW", "APPROVED",
            "REJECTED", "ACTIVE", "PAUSED", "ENDED");
    public static final Set<String> TYPES = Set.of("AMOUNT_OFF", "PERCENT_OFF");
    public static final Set<String> SCOPES = Set.of("ALL_STORE_PRODUCTS", "PRODUCT_LIST");

    private final CouponRepository repository;
    private final OpsSupport opsSupport;
    private final PromotionSupport promotionSupport;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final PromotionRedisGuard redisGuard;
    private final TransactionTemplate transactionTemplate;

    public CouponService(CouponRepository repository, OpsSupport opsSupport,
                         PromotionSupport promotionSupport, JdbcTemplate jdbcTemplate,
                         ObjectMapper objectMapper,
                         HttpIdempotencyCoordinator idempotencyCoordinator,
                         PromotionRedisGuard redisGuard,
                         PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.opsSupport = opsSupport;
        this.promotionSupport = promotionSupport;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.redisGuard = redisGuard;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public PageResult<CouponResponse> listOps(String userId, String storeId, String statusRaw,
                                              Integer page, Integer pageSize, String sortRaw) {
        opsSupport.requireRead(userId, storeId);
        String status = OpsSupport.validateEnum(statusRaw, "status", STATUSES, true);
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        String sort = OpsSupport.validateSort(sortRaw);
        long total = repository.count(storeId, status);
        List<CouponResponse> items = repository
                .list(storeId, status, sort, query.pageSize(), query.offset())
                .stream().map(row -> toCouponResponse(row, false)).toList();
        return PageResult.of(items, total, query);
    }

    public CouponResponse create(String userId, String storeId, CouponCreateRequest request) {
        opsSupport.requireWriteRole(userId, storeId);
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        String name = validateName(request.name());
        String couponType = OpsSupport.validateEnum(request.couponType(), "coupon_type", TYPES,
                false);
        long threshold = request.thresholdCents() == null ? 0L : request.thresholdCents();
        if (threshold < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "threshold_cents 不能为负",
                    Map.of("field", "threshold_cents"));
        }
        long discountAmount = request.discountAmountCents() == null ? 0L
                : request.discountAmountCents();
        int discountRate = request.discountRateBps() == null ? 0
                : request.discountRateBps();
        validateBenefit(couponType, discountAmount, discountRate);
        Long maxDiscount = request.maxDiscountCents();
        if (maxDiscount != null && maxDiscount < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "max_discount_cents 不能为负",
                    Map.of("field", "max_discount_cents"));
        }
        String scopeType = OpsSupport.validateEnum(request.scopeType(), "scope_type", SCOPES,
                false);
        String scopeIdsJson = validateScope(storeId, scopeType, request.scopeIdsJson());
        int totalQuantity = requirePositive(request.totalQuantity(), "total_quantity");
        int perUserLimit = requirePositive(request.perUserLimit(), "per_user_limit");
        LocalDateTime claimStart = OpsSupport.parseDateTime(request.claimStartAt(), "claim_start_at");
        LocalDateTime claimEnd = OpsSupport.parseDateTime(request.claimEndAt(), "claim_end_at");
        LocalDateTime useStart = OpsSupport.parseDateTime(request.useStartAt(), "use_start_at");
        LocalDateTime useEnd = OpsSupport.parseDateTime(request.useEndAt(), "use_end_at");
        validateWindows(claimStart, claimEnd, useStart, useEnd);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String couponId = UuidV7.nextString();
        return transactionTemplate.execute(tx -> {
            CouponRow row = new CouponRow(couponId, storeId, name, couponType, threshold,
                    couponType.equals("AMOUNT_OFF") ? discountAmount : 0L,
                    couponType.equals("PERCENT_OFF") ? discountRate : 0,
                    couponType.equals("PERCENT_OFF") ? maxDiscount : maxDiscount,
                    scopeType, scopeIdsJson, totalQuantity, 0, perUserLimit, claimStart, claimEnd,
                    useStart, useEnd, "DRAFT", null, 0L, userId, now, now);
            repository.insertCoupon(row);
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("coupon_id", couponId);
            after.put("name", name);
            after.put("coupon_type", couponType);
            after.put("status", "DRAFT");
            after.put("total_quantity", totalQuantity);
            after.put("per_user_limit", perUserLimit);
            promotionSupport.audit(storeId, userId, PromotionSupport.SOURCE_OPS_API, "COUPON",
                    couponId, "COUPON_CREATED", null, after);
            return toCouponResponse(row, false);
        });
    }

    public CouponResponse getOps(String userId, String storeId, String id) {
        opsSupport.requireRead(userId, storeId);
        OpsSupport.requireUuidPath(id, "优惠券不存在");
        CouponRow row = repository.findById(id).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "优惠券不存在"));
        if (!storeId.equals(row.storeId())) {
            opsSupport.crossStore(userId, row.storeId(), "coupon_belongs_to_other_store",
                    "/api/ops/coupons/" + id);
        }
        return toCouponResponse(row, true);
    }

    public CouponResponse update(String userId, String storeId, String id,
                                 CouponUpdateRequest request) {
        opsSupport.requireWriteRole(userId, storeId);
        OpsSupport.requireUuidPath(id, "优惠券不存在");
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        if (request.expectedVersion() != null && request.expectedVersion() < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "expected_version 不能为负",
                    Map.of("field", "expected_version"));
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        return transactionTemplate.execute(tx -> {
            CouponRow coupon = repository.findByIdForUpdate(id).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "优惠券不存在"));
            if (!storeId.equals(coupon.storeId())) {
                opsSupport.crossStore(userId, coupon.storeId(), "coupon_belongs_to_other_store",
                        "/api/ops/coupons/" + id);
            }
            if (!"DRAFT".equals(coupon.status()) && !"REJECTED".equals(coupon.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "仅 DRAFT/REJECTED 优惠券可编辑",
                        Map.of("status", coupon.status()));
            }
            if (request.expectedVersion() != null
                    && request.expectedVersion() != coupon.version()) {
                throw new ApiException(ErrorCode.VERSION_CONFLICT, "优惠券版本已变化",
                        Map.of("current_version", coupon.version()));
            }
            String name = request.name() == null ? coupon.name() : validateName(request.name());
            long threshold = request.thresholdCents() == null ? coupon.thresholdCents()
                    : request.thresholdCents();
            if (threshold < 0) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "threshold_cents 不能为负",
                        Map.of("field", "threshold_cents"));
            }
            long discountAmount = request.discountAmountCents() == null
                    ? coupon.discountAmountCents() : request.discountAmountCents();
            int discountRate = request.discountRateBps() == null ? coupon.discountRateBps()
                    : request.discountRateBps();
            validateBenefit(coupon.couponType(), discountAmount, discountRate);
            int totalQuantity = request.totalQuantity() == null ? coupon.totalQuantity()
                    : requirePositive(request.totalQuantity(), "total_quantity");
            if (totalQuantity < coupon.claimedQuantity()) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "total_quantity 不能小于已领取数量",
                        Map.of("field", "total_quantity"));
            }
            int perUserLimit = request.perUserLimit() == null ? coupon.perUserLimit()
                    : requirePositive(request.perUserLimit(), "per_user_limit");
            LocalDateTime claimStart = request.claimStartAt() == null ? coupon.claimStartAt()
                    : OpsSupport.parseDateTime(request.claimStartAt(), "claim_start_at");
            LocalDateTime claimEnd = request.claimEndAt() == null ? coupon.claimEndAt()
                    : OpsSupport.parseDateTime(request.claimEndAt(), "claim_end_at");
            LocalDateTime useStart = request.useStartAt() == null ? coupon.useStartAt()
                    : OpsSupport.parseDateTime(request.useStartAt(), "use_start_at");
            LocalDateTime useEnd = request.useEndAt() == null ? coupon.useEndAt()
                    : OpsSupport.parseDateTime(request.useEndAt(), "use_end_at");
            validateWindows(claimStart, claimEnd, useStart, useEnd);
            int updated = repository.updateCouponTerms(id, coupon.version(), name, threshold,
                    coupon.couponType().equals("AMOUNT_OFF") ? discountAmount : 0L,
                    coupon.couponType().equals("PERCENT_OFF") ? discountRate : 0,
                    totalQuantity, perUserLimit, claimStart, claimEnd, useStart, useEnd, now);
            if (updated != 1) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "优惠券状态或版本并发冲突");
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", coupon.status());
            before.put("name", coupon.name());
            before.put("version", coupon.version());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("coupon_id", id);
            after.put("status", "DRAFT");
            after.put("name", name);
            after.put("version", coupon.version() + 1);
            after.put("total_quantity", totalQuantity);
            after.put("per_user_limit", perUserLimit);
            promotionSupport.audit(storeId, userId, PromotionSupport.SOURCE_OPS_API, "COUPON",
                    id, "COUPON_UPDATED", before, after);
            return toCouponResponse(repository.findById(id).orElseThrow(), false);
        });
    }

    public CouponResponse manualTransition(String userId, String storeId, String id,
                                           String action, String idempotencyKey) {
        opsSupport.requireWriteRole(userId, storeId);
        OpsSupport.requireUuidPath(id, "优惠券不存在");
        String normalized = action == null ? "" : action.trim();
        if (!Set.of("pause", "resume", "end").contains(normalized)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "未知操作");
        }
        String scope = "POST:/api/ops/coupons/" + id + "/" + normalized + ":" + userId;
        boolean useIdempotency = idempotencyKey != null && !idempotencyKey.isBlank();
        String hash = sha256("coupon:" + normalized + ":" + id);
        if (useIdempotency) {
            HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(storeId, scope,
                    idempotencyKey, hash, "COUPON");
            if (claim.replay()) {
                return parseStoredCoupon(claim.responseBodyJson());
            }
        }
        try {
            return transactionTemplate.execute(tx -> transitionInTx(userId, storeId, id,
                    normalized, scope, idempotencyKey, useIdempotency));
        } catch (RuntimeException ex) {
            if (useIdempotency) {
                idempotencyCoordinator.fail(scope, idempotencyKey);
            }
            throw ex;
        }
    }

    private CouponResponse transitionInTx(String userId, String storeId, String id,
                                          String action, String scope, String idempotencyKey,
                                          boolean useIdempotency) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        CouponRow coupon = repository.findByIdForUpdate(id).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "优惠券不存在"));
        if (!storeId.equals(coupon.storeId())) {
            opsSupport.crossStore(userId, coupon.storeId(), "coupon_belongs_to_other_store",
                    "/api/ops/coupons/" + id);
        }
        String fromStatus = coupon.status();
        String toStatus;
        if ("pause".equals(action)) {
            if (!"ACTIVE".equals(fromStatus)) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "仅 ACTIVE 优惠券可暂停",
                        Map.of("status", fromStatus));
            }
            toStatus = "PAUSED";
        } else if ("resume".equals(action)) {
            if (!"PAUSED".equals(fromStatus)) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "仅 PAUSED 优惠券可恢复",
                        Map.of("status", fromStatus));
            }
            if (!coupon.useEndAt().isAfter(now)) {
                throw new ApiException(ErrorCode.COUPON_EXPIRED, "优惠券已过期",
                        Map.of("field", "use_end_at"));
            }
            toStatus = "ACTIVE";
        } else {
            if (!Set.of("ACTIVE", "PAUSED").contains(fromStatus)) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "当前优惠券状态不可结束",
                        Map.of("status", fromStatus));
            }
            toStatus = "ENDED";
        }
        int updated = repository.updateStatus(id, coupon.version(), fromStatus, toStatus, null, now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "优惠券状态并发冲突");
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", fromStatus);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("coupon_id", id);
        after.put("status", toStatus);
        after.put("version", coupon.version() + 1);
        after.put("changed_at", OpsSupport.instant(now));
        promotionSupport.audit(storeId, userId, PromotionSupport.SOURCE_OPS_API, "COUPON", id,
                "COUPON_" + action.toUpperCase(), before, after);
        promotionSupport.emitCouponChanged(storeId, id, toStatus, coupon.version() + 1);
        CouponRow latest = repository.findById(id).orElseThrow();
        CouponResponse response = toCouponResponse(latest, true);
        if (useIdempotency) {
            idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                    "COUPON", id);
        }
        return response;
    }

    public PageResult<CouponResponse> listMall(String storeIdRaw, Integer page, Integer pageSize,
                                                String sortRaw) {
        String storeId = OpsSupport.requireUuid(storeIdRaw, "store_id");
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        String sort = OpsSupport.validateSort(sortRaw);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        long total = repository.countMallClaimable(storeId, now);
        List<CouponResponse> items = repository
                .listMallClaimable(storeId, now, sort, query.pageSize(), query.offset())
                .stream().map(row -> toCouponResponse(row, false)).toList();
        return PageResult.of(items, total, query);
    }

    public UserCouponResponse claim(String userId, String couponId, String idempotencyKey) {
        validateIdempotencyKey(idempotencyKey);
        OpsSupport.requireUuidPath(couponId, "优惠券不存在");
        String scope = "POST:/api/mall/coupons/" + couponId + "/claim:" + userId;
        String requestHash = sha256("claim:" + couponId);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(null, scope,
                idempotencyKey, requestHash, "USER_COUPON");
        if (claim.replay()) {
            return parseStoredUserCoupon(claim.responseBodyJson());
        }
        String placeholderKey = "shopops:v1:coupon:idem:" + couponId + ":" + userId + ":"
                + idempotencyKey;
        if (!redisGuard.allowRate("shopops:v1:coupon:rl:" + couponId + ":" + userId, 30, 10)) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw new ApiException(ErrorCode.RATE_LIMITED, "领券请求过于频繁",
                    Map.of("retry_after_seconds", 1));
        }
        PromotionRedisGuard.Placeholder placeholder = redisGuard.acquirePlaceholder(
                placeholderKey, 60);
        if (!placeholder.proceed()) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw new ApiException(ErrorCode.RATE_LIMITED, "相同用户正在领取该优惠券",
                    Map.of("retry_after_seconds", 1));
        }
        try {
            return transactionTemplate.execute(tx -> claimInTx(userId, couponId, idempotencyKey,
                    scope));
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        } finally {
            redisGuard.releasePlaceholder(placeholderKey, placeholder.acquired());
        }
    }

    private UserCouponResponse claimInTx(String userId, String couponId, String idempotencyKey,
                                         String scope) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        CouponRow coupon = repository.findByIdForUpdate(couponId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "优惠券不存在"));
        if (!"ACTIVE".equals(coupon.status())) {
            throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "优惠券当前不可领取",
                    Map.of("status", coupon.status()));
        }
        if (now.isBefore(coupon.claimStartAt()) || now.isAfter(coupon.claimEndAt())) {
            throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "不在优惠券领取时间内");
        }
        if (!coupon.useEndAt().isAfter(now)) {
            throw new ApiException(ErrorCode.COUPON_EXPIRED, "优惠券已过期");
        }
        repository.expireUnusedForCouponUser(couponId, userId, now);
        int cumulative = repository.countCumulativeClaims(couponId, userId);
        if (cumulative >= coupon.perUserLimit()) {
            throw new ApiException(ErrorCode.COUPON_LIMIT_EXCEEDED,
                    ErrorCode.COUPON_LIMIT_EXCEEDED.description(),
                    Map.of("per_user_limit", coupon.perUserLimit(), "used", cumulative));
        }
        if (coupon.claimedQuantity() >= coupon.totalQuantity()) {
            throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "优惠券已领完");
        }
        int updated = repository.claimOne(couponId, coupon.version(), now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "优惠券已领完或状态并发冲突");
        }
        int claimNo = repository.maxClaimNo(couponId, userId) + 1;
        String userCouponId = UuidV7.nextString();
        UserCouponRow row = new UserCouponRow(userCouponId, coupon.storeId(), couponId, userId,
                claimNo, "UNUSED", now, null, null, null, coupon.useEndAt(), 0L);
        repository.insertUserCoupon(row);
        promotionSupport.emitCouponClaimed(coupon.storeId(), couponId, userCouponId, userId, 1L);
        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("user_coupon_id", userCouponId);
        auditAfter.put("coupon_id", couponId);
        auditAfter.put("claim_no", claimNo);
        auditAfter.put("status", "UNUSED");
        auditAfter.put("expire_at", OpsSupport.instant(coupon.useEndAt()));
        promotionSupport.audit(coupon.storeId(), userId, PromotionSupport.SOURCE_MALL_API,
                "USER_COUPON", userCouponId, "COUPON_CLAIMED", null, auditAfter);
        UserCouponResponse response = toUserCouponResponse(row);
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                "USER_COUPON", userCouponId);
        return response;
    }

    public PageResult<UserCouponResponse> listMyCoupons(String userId, Integer page,
                                                        Integer pageSize, String sortRaw) {
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        String sort = OpsSupport.validateSort(sortRaw);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        repository.expireUnusedForUser(userId, now);
        long total = repository.countUserCoupons(userId, null);
        List<UserCouponResponse> items = repository
                .listUserCoupons(userId, null, sort, query.pageSize(), query.offset())
                .stream().map(CouponService::toUserCouponResponse).toList();
        return PageResult.of(items, total, query);
    }

    public CouponResponse toCouponResponse(CouponRow row, boolean includeStats) {
        List<String> scopeIds = parseScopeIds(row.scopeIdsJson());
        Map<String, Object> stats = includeStats ? buildStatistics(row) : null;
        Integer usedQuantity = includeStats ? ((Number) stats.get("used_quantity")).intValue()
                : null;
        Integer lockedQuantity = includeStats ? ((Number) stats.get("locked_quantity")).intValue()
                : null;
        Long usedAmount = includeStats ? ((Number) stats.get("used_amount_cents")).longValue()
                : null;
        return new CouponResponse(row.id(), row.storeId(), row.name(), row.couponType(),
                row.thresholdCents(), row.discountAmountCents(), row.discountRateBps(),
                row.maxDiscountCents(), row.scopeType(), scopeIds, row.totalQuantity(),
                row.claimedQuantity(), row.perUserLimit(), row.claimStartAt(), row.claimEndAt(),
                row.useStartAt(), row.useEndAt(), row.status(), row.approvalId(), row.version(),
                stats, stats, usedQuantity, lockedQuantity, usedAmount);
    }

    public static UserCouponResponse toUserCouponResponse(UserCouponRow row) {
        return new UserCouponResponse(row.id(), row.storeId(), row.couponId(), row.userId(),
                row.claimNo(), row.status(), row.claimedAt(), row.lockedOrderId(),
                row.usedOrderId(), row.usedAt(), row.expireAt());
    }

    private Map<String, Object> buildStatistics(CouponRow coupon) {
        Map<String, Long> userStatus = new LinkedHashMap<>();
        for (String status : List.of("UNUSED", "LOCKED", "USED", "EXPIRED")) {
            userStatus.put(status, 0L);
        }
        List<Map<String, Object>> counts = jdbcTemplate.queryForList(
                "SELECT status, COUNT(*) AS cnt FROM user_coupons WHERE coupon_id = ? GROUP BY status",
                coupon.id());
        for (Map<String, Object> row : counts) {
            userStatus.put(String.valueOf(row.get("status")),
                    ((Number) row.get("cnt")).longValue());
        }
        Map<String, Long> usageStatus = new LinkedHashMap<>();
        for (String status : List.of("LOCKED", "USED", "RELEASED", "RETURNED")) {
            usageStatus.put(status, 0L);
        }
        List<Map<String, Object>> usageCounts = jdbcTemplate.queryForList(
                "SELECT us.status, COUNT(*) AS cnt, COALESCE(SUM(us.discount_cents), 0) AS amount "
                        + "FROM coupon_usages us JOIN user_coupons uc ON uc.id = us.user_coupon_id "
                        + "WHERE uc.coupon_id = ? GROUP BY us.status", coupon.id());
        Map<String, Long> usageAmounts = new LinkedHashMap<>();
        for (Map<String, Object> row : usageCounts) {
            String status = String.valueOf(row.get("status"));
            usageStatus.put(status, ((Number) row.get("cnt")).longValue());
            usageAmounts.put(status, ((Number) row.get("amount")).longValue());
        }
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("coupon_id", coupon.id());
        stats.put("status", coupon.status());
        stats.put("total_quantity", coupon.totalQuantity());
        stats.put("claimed_quantity", coupon.claimedQuantity());
        stats.put("remaining_quantity", Math.max(0, coupon.totalQuantity() - coupon.claimedQuantity()));
        stats.put("unused_quantity", userStatus.get("UNUSED"));
        stats.put("locked_quantity", userStatus.get("LOCKED"));
        stats.put("used_quantity", userStatus.get("USED"));
        stats.put("expired_quantity", userStatus.get("EXPIRED"));
        stats.put("user_coupon_status_counts", userStatus);
        stats.put("usage_status_counts", usageStatus);
        stats.put("usage_amount_cents", usageAmounts);
        long activeUsedAmount = usageAmounts.getOrDefault("USED", 0L);
        long redeemedAmount = activeUsedAmount + usageAmounts.getOrDefault("RETURNED", 0L);
        stats.put("used_amount_cents", redeemedAmount);
        stats.put("active_used_amount_cents", activeUsedAmount);
        stats.put("locked_amount_cents", usageAmounts.getOrDefault("LOCKED", 0L));
        stats.put("returned_quantity", usageStatus.get("RETURNED"));
        stats.put("released_quantity", usageStatus.get("RELEASED"));
        stats.put("claimed_count", coupon.claimedQuantity());
        stats.put("unused_count", userStatus.get("UNUSED"));
        stats.put("locked_count", userStatus.get("LOCKED"));
        stats.put("used_count", userStatus.get("USED"));
        stats.put("expired_count", userStatus.get("EXPIRED"));
        stats.put("returned_count", usageStatus.get("RETURNED"));
        stats.put("released_count", usageStatus.get("RELEASED"));
        stats.put("discount_amount_cents", usageAmounts.getOrDefault("USED", 0L)
                + usageAmounts.getOrDefault("RETURNED", 0L));
        stats.put("total_discount_cents", usageAmounts.values().stream().mapToLong(Long::longValue).sum());
        Long paidGmv = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(payable_cents), 0) FROM orders WHERE store_id = ? "
                        + "AND coupon_id = ? AND paid_at IS NOT NULL",
                Long.class, coupon.storeId(), coupon.id());
        Long refundCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM refunds r JOIN orders o ON o.id = r.order_id "
                        + "AND o.store_id = r.store_id WHERE o.store_id = ? AND o.coupon_id = ? "
                        + "AND r.status = 'SUCCEEDED'", Long.class, coupon.storeId(), coupon.id());
        Long refundAmount = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(r.amount_cents), 0) FROM refunds r JOIN orders o ON o.id = r.order_id "
                        + "AND o.store_id = r.store_id WHERE o.store_id = ? AND o.coupon_id = ? "
                        + "AND r.status = 'SUCCEEDED'", Long.class, coupon.storeId(), coupon.id());
        stats.put("paid_gmv_cents", paidGmv == null ? 0L : paidGmv);
        stats.put("gmv_cents", paidGmv == null ? 0L : paidGmv);
        stats.put("refund_count", refundCount == null ? 0L : refundCount);
        stats.put("refund_amount_cents", refundAmount == null ? 0L : refundAmount);
        return stats;
    }

    public String validateScope(String storeId, String scopeType, List<String> scopeIds) {
        if ("ALL_STORE_PRODUCTS".equals(scopeType)) {
            return null;
        }
        if (scopeIds == null || scopeIds.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "PRODUCT_LIST 需要 scope_ids_json",
                    Map.of("field", "scope_ids_json"));
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String id : scopeIds) {
            String value = id == null ? null : id.trim();
            if (value == null || !OpsSupport.isUuid(value)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "scope_ids_json 必须为 UUID 数组",
                        Map.of("field", "scope_ids_json"));
            }
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM products WHERE id = ? AND store_id = ? AND deleted_at IS NULL",
                    Integer.class, value, storeId);
            if (count == null || count == 0) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR,
                        "scope_ids_json 商品不存在或不属于当前店铺",
                        Map.of("field", "scope_ids_json"));
            }
            unique.add(value);
        }
        try {
            return objectMapper.writeValueAsString(new ArrayList<>(unique));
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "scope_ids_json 序列化失败");
        }
    }

    private List<String> parseScopeIds(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode node = objectMapper.readTree(raw);
            if (!node.isArray()) {
                return null;
            }
            List<String> ids = new ArrayList<>();
            for (com.fasterxml.jackson.databind.JsonNode item : node) {
                if (item.isTextual()) {
                    ids.add(item.asText());
                }
            }
            return ids;
        } catch (Exception ex) {
            return null;
        }
    }

    public static void validateBenefit(String couponType, long discountAmount, int discountRate) {
        if ("AMOUNT_OFF".equals(couponType)) {
            if (discountAmount < 0) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR,
                        "AMOUNT_OFF 的 discount_amount_cents 不能为负",
                        Map.of("field", "discount_amount_cents"));
            }
            if (discountRate != 0) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR,
                        "AMOUNT_OFF 不可设置 discount_rate_bps",
                        Map.of("field", "discount_rate_bps"));
            }
        } else if ("PERCENT_OFF".equals(couponType)) {
            if (discountRate < 0 || discountRate > 10000) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR,
                        "discount_rate_bps 必须在 0-10000",
                        Map.of("field", "discount_rate_bps"));
            }
            if (discountAmount != 0) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR,
                        "PERCENT_OFF 不可设置 discount_amount_cents",
                        Map.of("field", "discount_amount_cents"));
            }
        } else {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "coupon_type 不合法",
                    Map.of("field", "coupon_type"));
        }
    }

    private static String validateName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty() || name.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "优惠券名称长度须为 1-128",
                    Map.of("field", "name"));
        }
        return name;
    }

    private static int requirePositive(Integer value, String field) {
        if (value == null || value < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 必须大于等于 1",
                    Map.of("field", field));
        }
        return value;
    }

    private static void validateWindows(LocalDateTime claimStart, LocalDateTime claimEnd,
                                        LocalDateTime useStart, LocalDateTime useEnd) {
        if (claimEnd.isBefore(claimStart)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "claim_end_at 不能早于 claim_start_at",
                    Map.of("field", "claim_end_at"));
        }
        if (useEnd.isBefore(useStart)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "use_end_at 不能早于 use_start_at",
                    Map.of("field", "use_end_at"));
        }
    }

    private CouponResponse parseStoredCoupon(String json) {
        try {
            return objectMapper.readValue(json, CouponResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to parse stored response");
        }
    }

    private UserCouponResponse parseStoredUserCoupon(String json) {
        try {
            return objectMapper.readValue(json, UserCouponResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to parse stored response");
        }
    }

    private static void validateIdempotencyKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 长度须为 8-128",
                    Map.of("field", "Idempotency-Key"));
        }
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
