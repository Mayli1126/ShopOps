package com.shopops.promotion.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.support.OpsSupport;
import com.shopops.order.repository.OrderRows.OrderRow;
import com.shopops.promotion.repository.CouponRepository;
import com.shopops.promotion.repository.PromotionRows.CouponRow;
import com.shopops.promotion.repository.PromotionRows.CouponUsageRow;
import com.shopops.promotion.repository.PromotionRows.UserCouponRow;
import org.springframework.stereotype.Component;

import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * T18 coupon eligibility/discount calculation + order/payment/refund lifecycle hooks.
 * Discount allocation follows ADR 0007: proportional to line_amount_cents, largest remainder,
 * equal remainders ordered by order_item.id ascending (caller supplies final order_item ids).
 */
@Component
public class CouponCheckoutService {
    private final CouponRepository repository;
    private final PromotionSupport promotionSupport;
    private final ObjectMapper objectMapper;

    public CouponCheckoutService(CouponRepository repository, PromotionSupport promotionSupport,
                                 ObjectMapper objectMapper) {
        this.repository = repository;
        this.promotionSupport = promotionSupport;
        this.objectMapper = objectMapper;
    }

    public Evaluation evaluate(String userId, String storeId, List<QuoteLine> lines,
                               String rawCouponId, LocalDateTime now) {
        if (rawCouponId == null || rawCouponId.isBlank()) {
            throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "coupon_id 不能为空",
                    Map.of("field", "coupon_id"));
        }
        String couponToken = rawCouponId.trim();
        if (!OpsSupport.isUuid(couponToken)) {
            throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "优惠券不存在或不可用",
                    Map.of("field", "coupon_id"));
        }
        for (QuoteLine line : lines) {
            if (!line.allowCoupon()) {
                throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "秒杀商品不参与优惠券叠加",
                        Map.of("field", "coupon_id", "product_id", line.productId()));
            }
        }
        UserCouponRow userCoupon = repository.findUserCouponByIdAndUser(couponToken, userId,
                storeId).orElse(null);
        CouponRow coupon;
        if (userCoupon != null) {
            coupon = repository.findById(userCoupon.couponId()).orElseThrow(() ->
                    new ApiException(ErrorCode.COUPON_UNAVAILABLE, "优惠券不存在或不可用",
                            Map.of("field", "coupon_id")));
            if (!storeId.equals(coupon.storeId())) {
                throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "优惠券不适用于当前店铺",
                        Map.of("field", "coupon_id"));
            }
        } else {
            coupon = repository.findById(couponToken).orElse(null);
            if (coupon == null || !storeId.equals(coupon.storeId())) {
                throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "优惠券不存在、不属于当前用户或不适用",
                        Map.of("field", "coupon_id"));
            }
            Optional<UserCouponRow> owned = repository.findUsableUserCouponForTemplate(
                    coupon.id(), userId, storeId, now);
            if (owned.isEmpty()) {
                Optional<UserCouponRow> any = repository.listUserCouponsByCoupon(coupon.id())
                        .stream().filter(row -> userId.equals(row.userId())).findFirst();
                if (any.isPresent()) {
                    UserCouponRow row = any.get();
                    if ("EXPIRED".equals(row.status()) || !row.expireAt().isAfter(now)) {
                        throw new ApiException(ErrorCode.COUPON_EXPIRED, "优惠券已过期",
                                Map.of("field", "coupon_id"));
                    }
                    throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "优惠券已锁定或已使用",
                            Map.of("field", "coupon_id", "status", row.status()));
                }
                throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "优惠券不存在或不属于当前用户",
                        Map.of("field", "coupon_id"));
            }
            userCoupon = owned.get();
        }
        if ("EXPIRED".equals(userCoupon.status()) || !userCoupon.expireAt().isAfter(now)) {
            throw new ApiException(ErrorCode.COUPON_EXPIRED, ErrorCode.COUPON_EXPIRED.description(),
                    Map.of("field", "coupon_id"));
        }
        if (!"UNUSED".equals(userCoupon.status())) {
            throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "优惠券已锁定或已使用",
                    Map.of("field", "coupon_id", "status", userCoupon.status()));
        }
        if (now.isBefore(coupon.useStartAt())) {
            throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "优惠券尚未到使用时间",
                    Map.of("field", "coupon_id"));
        }
        if (!now.isBefore(coupon.useEndAt())) {
            throw new ApiException(ErrorCode.COUPON_EXPIRED, ErrorCode.COUPON_EXPIRED.description(),
                    Map.of("field", "coupon_id"));
        }
        Set<String> scopeIds = parseScopeIds(coupon.scopeIdsJson());
        boolean[] eligible = new boolean[lines.size()];
        long eligibleAmount = 0L;
        for (int i = 0; i < lines.size(); i++) {
            QuoteLine line = lines.get(i);
            boolean match = "ALL_STORE_PRODUCTS".equals(coupon.scopeType())
                    || ("PRODUCT_LIST".equals(coupon.scopeType())
                    && scopeIds.contains(line.productId()));
            if (match && line.allowCoupon()) {
                eligible[i] = true;
                eligibleAmount = Math.addExact(eligibleAmount, line.lineAmountCents());
            }
        }
        if (eligibleAmount <= 0L || eligibleAmount < coupon.thresholdCents()) {
            throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "未达到优惠券使用门槛或不在适用范围",
                    Map.of("field", "coupon_id", "eligible_amount_cents", eligibleAmount,
                            "threshold_cents", coupon.thresholdCents()));
        }
        long discount;
        if ("AMOUNT_OFF".equals(coupon.couponType())) {
            discount = Math.min(coupon.discountAmountCents(), eligibleAmount);
        } else {
            BigInteger product = BigInteger.valueOf(eligibleAmount)
                    .multiply(BigInteger.valueOf(coupon.discountRateBps()))
                    .add(BigInteger.valueOf(5000));
            long raw = product.divide(BigInteger.valueOf(10000)).longValue();
            discount = Math.min(raw, eligibleAmount);
            if (coupon.maxDiscountCents() != null) {
                discount = Math.min(discount, coupon.maxDiscountCents());
            }
        }
        if (discount <= 0L) {
            throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "优惠金额必须大于 0",
                    Map.of("field", "coupon_id"));
        }
        return new Evaluation(coupon, userCoupon, discount, eligible, eligibleAmount, lines);
    }

    /** Allocates discount across eligible lines using final keys (e.g. order_item.id) tie-break. */
    public Map<String, Long> allocate(Evaluation evaluation, List<String> finalKeys) {
        if (finalKeys.size() != evaluation.lines().size()) {
            throw new IllegalStateException("finalKeys size mismatch");
        }
        Map<String, Long> shares = new LinkedHashMap<>();
        for (String key : finalKeys) {
            shares.put(key, 0L);
        }
        if (evaluation.discountCents() <= 0L) {
            return shares;
        }
        long eligibleAmount = evaluation.eligibleAmountCents();
        long discount = evaluation.discountCents();
        List<AllocPart> parts = new ArrayList<>();
        long allocated = 0L;
        for (int i = 0; i < evaluation.lines().size(); i++) {
            String key = finalKeys.get(i);
            if (!evaluation.eligible()[i]) {
                continue;
            }
            long lineAmount = evaluation.lines().get(i).lineAmountCents();
            BigInteger[] divRem = BigInteger.valueOf(discount)
                    .multiply(BigInteger.valueOf(lineAmount))
                    .divideAndRemainder(BigInteger.valueOf(eligibleAmount));
            long base = divRem[0].longValue();
            long remainder = divRem[1].longValue();
            shares.put(key, base);
            allocated += base;
            parts.add(new AllocPart(key, remainder, lineAmount));
        }
        long leftover = discount - allocated;
        parts.sort(Comparator.comparingLong(AllocPart::remainder).reversed()
                .thenComparing(AllocPart::key));
        for (int i = 0; i < leftover && i < parts.size(); i++) {
            AllocPart part = parts.get(i);
            long current = shares.get(part.key());
            if (current < part.lineAmountCents()) {
                shares.put(part.key(), current + 1);
            } else if (parts.size() > 0) {
                // fallback: find another line with capacity
                for (AllocPart candidate : parts) {
                    long value = shares.get(candidate.key());
                    if (value < candidate.lineAmountCents()) {
                        shares.put(candidate.key(), value + 1);
                        break;
                    }
                }
            }
        }
        return shares;
    }

    /** Locks the user coupon UNUSED->LOCKED and writes coupon_usages(LOCKED) inside order tx. */
    public void lockForOrderInTx(Evaluation evaluation, String orderId, LocalDateTime now) {
        UserCouponRow userCoupon = evaluation.userCoupon();
        int locked = repository.lockUserCoupon(userCoupon.id(), userCoupon.version(), orderId, now);
        if (locked != 1) {
            throw new ApiException(ErrorCode.COUPON_UNAVAILABLE, "优惠券已被锁定、使用或过期",
                    Map.of("field", "coupon_id"));
        }
        repository.insertUsage(new CouponUsageRow(UuidV7.nextString(),
                userCoupon.storeId(), userCoupon.id(), orderId, "LOCKED",
                evaluation.discountCents(), "coupon-lock-" + orderId));
    }

    /** Payment success: LOCKED -> USED and coupon_usages LOCKED -> USED. Idempotent. */
    public void redeemForOrderInTx(String storeId, String orderId, LocalDateTime now) {
        CouponUsageRow usage = repository.findUsageByOrderId(orderId).orElse(null);
        if (usage == null || !"LOCKED".equals(usage.status())) {
            return;
        }
        UserCouponRow userCoupon = repository.findUserCouponByIdForUpdate(usage.userCouponId())
                .orElse(null);
        if (userCoupon == null || !"LOCKED".equals(userCoupon.status())) {
            return;
        }
        if (!orderId.equals(userCoupon.lockedOrderId())) {
            return;
        }
        int updated = repository.markUserCouponUsed(userCoupon.id(), userCoupon.version(), orderId,
                now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "优惠券核销并发冲突");
        }
        repository.updateUsageStatus(usage.id(), "LOCKED", "USED", now);
        promotionSupport.emitCouponUsed(storeId, userCoupon.couponId(), userCoupon.id(), orderId,
                userCoupon.version() + 1);
        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("user_coupon_id", userCoupon.id());
        auditAfter.put("coupon_id", userCoupon.couponId());
        auditAfter.put("order_id", orderId);
        auditAfter.put("status", "USED");
        auditAfter.put("discount_cents", usage.discountCents());
        promotionSupport.audit(storeId, null, PromotionSupport.SOURCE_PAYMENT, "USER_COUPON",
                userCoupon.id(), "COUPON_USED", null, auditAfter);
    }

    /** Pending order cancel/timeout: LOCKED -> UNUSED or EXPIRED, usage LOCKED -> RELEASED. */
    public void releaseForOrderInTx(String storeId, String orderId, LocalDateTime now) {
        CouponUsageRow usage = repository.findUsageByOrderId(orderId).orElse(null);
        if (usage == null || !"LOCKED".equals(usage.status())) {
            return;
        }
        UserCouponRow userCoupon = repository.findUserCouponByIdForUpdate(usage.userCouponId())
                .orElse(null);
        if (userCoupon == null || !"LOCKED".equals(userCoupon.status())) {
            return;
        }
        CouponRow coupon = repository.findById(userCoupon.couponId()).orElse(null);
        boolean expired = !userCoupon.expireAt().isAfter(now)
                || (coupon != null && !coupon.useEndAt().isAfter(now));
        int updated = repository.releaseLockedUserCoupon(userCoupon.id(), userCoupon.version(),
                expired, now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "优惠券释放并发冲突");
        }
        repository.updateUsageStatus(usage.id(), "LOCKED", "RELEASED", now);
        promotionSupport.emitCouponReleased(storeId, userCoupon.couponId(), userCoupon.id(),
                orderId, userCoupon.version() + 1);
        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("user_coupon_id", userCoupon.id());
        auditAfter.put("coupon_id", userCoupon.couponId());
        auditAfter.put("order_id", orderId);
        auditAfter.put("status", expired ? "EXPIRED" : "UNUSED");
        promotionSupport.audit(storeId, null, PromotionSupport.SOURCE_ORDER_CANCEL,
                "USER_COUPON", userCoupon.id(), "COUPON_RELEASED", null, auditAfter);
    }

    /**
     * Full refund only: USED -> UNUSED when not past use_end_at/expire_at, otherwise EXPIRED;
     * usage USED -> RETURNED. Idempotent (no-op when not USED).
     */
    public void returnOnFullRefundInTx(OrderRow order, LocalDateTime now) {
        if (order.couponId() == null) {
            return;
        }
        CouponUsageRow usage = repository.findUsageByOrderId(order.id()).orElse(null);
        if (usage == null || !"USED".equals(usage.status())) {
            return;
        }
        UserCouponRow userCoupon = repository.findUserCouponByIdForUpdate(usage.userCouponId())
                .orElse(null);
        if (userCoupon == null || !"USED".equals(userCoupon.status())) {
            return;
        }
        CouponRow coupon = repository.findById(userCoupon.couponId()).orElse(null);
        boolean expired = !userCoupon.expireAt().isAfter(now)
                || (coupon != null && !coupon.useEndAt().isAfter(now));
        int updated = repository.returnUsedUserCoupon(userCoupon.id(), userCoupon.version(),
                expired, now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "优惠券退回并发冲突");
        }
        repository.updateUsageStatus(usage.id(), "USED", "RETURNED", now);
        promotionSupport.emitCouponReleased(order.storeId(), userCoupon.couponId(),
                userCoupon.id(), order.id(), userCoupon.version() + 1);
        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("user_coupon_id", userCoupon.id());
        auditAfter.put("coupon_id", userCoupon.couponId());
        auditAfter.put("order_id", order.id());
        auditAfter.put("status", expired ? "EXPIRED" : "UNUSED");
        auditAfter.put("refund_idempotent_basis", "coupon_usages.status=USED->RETURNED");
        promotionSupport.audit(order.storeId(), null, PromotionSupport.SOURCE_REFUND,
                "USER_COUPON", userCoupon.id(),
                expired ? "COUPON_RETURN_EXPIRED" : "COUPON_RETURNED", null, auditAfter);
    }

    private Set<String> parseScopeIds(String raw) {
        Set<String> result = new HashSet<>();
        if (raw == null || raw.isBlank()) {
            return result;
        }
        try {
            JsonNode node = objectMapper.readTree(raw);
            if (node.isArray()) {
                for (JsonNode item : node) {
                    if (item.isTextual()) {
                        result.add(item.asText());
                    }
                }
            }
        } catch (Exception ignored) {
            // malformed scope is treated as empty -> COUPON_UNAVAILABLE
        }
        return result;
    }

    public record QuoteLine(String key, String productId, long lineAmountCents,
                            boolean allowCoupon) {
    }

    public record Evaluation(CouponRow coupon, UserCouponRow userCoupon, long discountCents,
                             boolean[] eligible, long eligibleAmountCents, List<QuoteLine> lines) {
    }

    private record AllocPart(String key, long remainder, long lineAmountCents) {
    }
}
