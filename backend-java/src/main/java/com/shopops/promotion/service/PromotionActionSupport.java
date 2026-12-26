package com.shopops.promotion.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.json.JsonCanonicalizer;
import com.shopops.common.support.OpsSupport;
import com.shopops.promotion.repository.CouponRepository;
import com.shopops.promotion.repository.FlashSaleRepository;
import com.shopops.promotion.repository.PromotionRows.CouponRow;
import com.shopops.promotion.repository.PromotionRows.FlashActivityRow;
import com.shopops.promotion.repository.PromotionRows.FlashItemRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Shared helpers for T18 production promotion ActionHandlers. */
@Component
public class PromotionActionSupport {
    private final FlashSaleRepository flashSaleRepository;
    private final CouponRepository couponRepository;
    private final PromotionSupport support;
    private final OpsSupport opsSupport;
    private final JdbcTemplate jdbcTemplate;

    public PromotionActionSupport(FlashSaleRepository flashSaleRepository,
                                  CouponRepository couponRepository, PromotionSupport support,
                                  OpsSupport opsSupport, JdbcTemplate jdbcTemplate) {
        this.flashSaleRepository = flashSaleRepository;
        this.couponRepository = couponRepository;
        this.support = support;
        this.opsSupport = opsSupport;
        this.jdbcTemplate = jdbcTemplate;
    }

    public FlashSaleRepository flashRepo() {
        return flashSaleRepository;
    }

    public CouponRepository couponRepo() {
        return couponRepository;
    }

    public PromotionSupport support() {
        return support;
    }

    public OpsSupport opsSupport() {
        return opsSupport;
    }

    public FlashActivityRow lockFlash(String storeId, String actorId, String activityId,
                                      String path) {
        if (!OpsSupport.isUuid(activityId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "秒杀活动不存在");
        }
        FlashActivityRow row = flashSaleRepository.findActivityByIdForUpdate(activityId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "秒杀活动不存在"));
        if (!storeId.equals(row.storeId())) {
            opsSupport.crossStore(actorId, row.storeId(), "flash_sale_belongs_to_other_store", path);
        }
        return row;
    }

    public CouponRow lockCoupon(String storeId, String actorId, String couponId, String path) {
        if (!OpsSupport.isUuid(couponId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "优惠券不存在");
        }
        CouponRow row = couponRepository.findByIdForUpdate(couponId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "优惠券不存在"));
        if (!storeId.equals(row.storeId())) {
            opsSupport.crossStore(actorId, row.storeId(), "coupon_belongs_to_other_store", path);
        }
        return row;
    }

    public static String parseActivityId(JsonNode params) {
        return parseUuidField(params, "activity_id");
    }

    public static String parseCouponId(JsonNode params) {
        return parseUuidField(params, "coupon_id");
    }

    private static String parseUuidField(JsonNode params, String field) {
        JsonNode node = params == null ? null : params.get(field);
        if (node == null || !node.isTextual() || !OpsSupport.isUuid(node.asText())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 必须为 UUID",
                    Map.of("field", field));
        }
        return node.asText();
    }

    public static long parseExpectedVersion(JsonNode params, boolean execution) {
        JsonNode node = params == null ? null : params.get("expected_version");
        if (node == null || !node.isIntegralNumber() || node.asLong() < 0) {
            if (execution) {
                throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false,
                        "expected_version 非法");
            }
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "expected_version 非法",
                    Map.of("field", "expected_version"));
        }
        return node.asLong();
    }

    public static JsonNode parseTermsSnapshot(JsonNode params, boolean execution) {
        JsonNode node = params == null ? null : params.get("terms_snapshot");
        if (node == null || !node.isObject()) {
            if (execution) {
                throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false,
                        "terms_snapshot 非法");
            }
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "terms_snapshot 必须为对象",
                    Map.of("field", "terms_snapshot"));
        }
        return node;
    }

    public static List<IncreaseItem> parseIncreaseItems(JsonNode params, boolean execution) {
        JsonNode items = params == null ? null : params.get("items");
        if (items == null || !items.isArray() || items.isEmpty()) {
            return failItems(execution, "items 不能为空");
        }
        List<IncreaseItem> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode item : items) {
            if (item == null || !item.isObject()) {
                return failItems(execution, "items 条目必须为对象");
            }
            JsonNode idNode = item.get("activity_item_id");
            JsonNode deltaNode = item.get("delta");
            if (idNode == null || !idNode.isTextual() || !OpsSupport.isUuid(idNode.asText())) {
                return failItems(execution, "activity_item_id 必须为 UUID");
            }
            if (deltaNode == null || !deltaNode.isIntegralNumber() || deltaNode.asLong() < 1) {
                return failItems(execution, "delta 必须大于等于 1");
            }
            if (!seen.add(idNode.asText())) {
                return failItems(execution, "items 不能重复 activity_item_id");
            }
            result.add(new IncreaseItem(idNode.asText(), deltaNode.asInt()));
        }
        return result;
    }

    private static <T> List<T> failItems(boolean execution, String message) {
        if (execution) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, message);
        }
        throw new ApiException(ErrorCode.VALIDATION_ERROR, message,
                Map.of("field", "items"));
    }

    public void validateFlashTermsForPublish(FlashActivityRow activity, List<FlashItemRow> items,
                                             boolean execution, LocalDateTime now) {
        if (activity.name() == null || activity.name().isBlank()
                || activity.name().length() > 128) {
            throw failure(execution, "STATE_CONFLICT", "活动名称不合法");
        }
        if (!activity.startAt().isAfter(now)) {
            throw failure(execution, "STATE_CONFLICT", "秒杀活动开始时间必须晚于当前时间");
        }
        if (!activity.endAt().isAfter(activity.startAt())) {
            throw failure(execution, "STATE_CONFLICT", "活动结束时间必须晚于开始时间");
        }
        if (items.isEmpty()) {
            throw failure(execution, "STATE_CONFLICT", "活动商品不能为空");
        }
        Set<String> skus = new HashSet<>();
        for (FlashItemRow item : items) {
            if (item.salePriceCents() < 0 || item.activityStock() < 1
                    || item.remainingStock() != item.activityStock()
                    || item.perUserLimit() < 1) {
                throw failure(execution, "STATE_CONFLICT", "活动商品价格/库存/限购不合法");
            }
            if (!skus.add(item.skuId())) {
                throw failure(execution, "STATE_CONFLICT", "活动商品 SKU 重复");
            }
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT s.store_id, s.price_cents, s.status, s.deleted_at, "
                            + "p.status AS product_status, p.deleted_at AS product_deleted_at "
                            + "FROM product_skus s LEFT JOIN products p ON p.id = s.product_id "
                            + "WHERE s.id = ?", item.skuId());
            if (rows.isEmpty()) {
                throw failure(execution, "STATE_CONFLICT", "活动商品 SKU 不存在");
            }
            Map<String, Object> sku = rows.get(0);
            if (!activity.storeId().equals(String.valueOf(sku.get("store_id")))
                    || sku.get("deleted_at") != null || sku.get("product_deleted_at") != null
                    || !"ACTIVE".equals(String.valueOf(sku.get("status")))) {
                throw failure(execution, "STATE_CONFLICT", "活动商品 SKU 不属于当前店铺或不可用");
            }
            if (item.salePriceCents() > ((Number) sku.get("price_cents")).longValue()) {
                throw failure(execution, "STATE_CONFLICT", "秒杀价不能高于当前 SKU 售价");
            }
        }
    }

    public void validateCouponTermsForPublish(CouponRow coupon, boolean execution,
                                              LocalDateTime now) {
        if (coupon.name() == null || coupon.name().isBlank() || coupon.name().length() > 128) {
            throw failure(execution, "STATE_CONFLICT", "优惠券名称不合法");
        }
        if (!"AMOUNT_OFF".equals(coupon.couponType())
                && !"PERCENT_OFF".equals(coupon.couponType())) {
            throw failure(execution, "STATE_CONFLICT", "优惠券类型不合法");
        }
        if ("AMOUNT_OFF".equals(coupon.couponType())) {
            if (coupon.discountAmountCents() < 0 || coupon.discountRateBps() != 0) {
                throw failure(execution, "STATE_CONFLICT", "满减券金额条款不合法");
            }
        } else {
            if (coupon.discountRateBps() < 0 || coupon.discountRateBps() > 10000
                    || coupon.discountAmountCents() != 0) {
                throw failure(execution, "STATE_CONFLICT", "折扣券折扣率条款不合法");
            }
        }
        if (coupon.thresholdCents() < 0
                || (coupon.maxDiscountCents() != null && coupon.maxDiscountCents() < 0)
                || coupon.totalQuantity() < 1 || coupon.perUserLimit() < 1
                || coupon.claimEndAt().isBefore(coupon.claimStartAt())
                || coupon.useEndAt().isBefore(coupon.useStartAt())
                || !coupon.useEndAt().isAfter(now)) {
            throw failure(execution, "STATE_CONFLICT", "优惠券数量、时间或门槛条款不合法");
        }
    }

    public boolean snapshotMatches(JsonNode expected, JsonNode actual) {
        if (expected == null || actual == null) {
            return false;
        }
        try {
            return JsonCanonicalizer.canonicalize(expected).equals(
                    JsonCanonicalizer.canonicalize(actual));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public static RuntimeException failure(boolean execution, String errorType, String message) {
        if (execution) {
            return new ActionExecutionException(errorType, false, message);
        }
        ErrorCode code;
        try {
            code = ErrorCode.fromCode(errorType);
        } catch (IllegalArgumentException ex) {
            code = ErrorCode.STATE_CONFLICT;
        }
        return new ApiException(code, message);
    }

    public record IncreaseItem(String activityItemId, int delta) {
    }
}
