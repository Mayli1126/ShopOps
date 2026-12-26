package com.shopops.promotion.service;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.support.OpsSupport;
import com.shopops.promotion.repository.CouponRepository;
import com.shopops.promotion.repository.FlashSaleRepository;
import com.shopops.promotion.repository.PromotionRows.CouponRow;
import com.shopops.promotion.repository.PromotionRows.FlashActivityRow;
import com.shopops.promotion.repository.PromotionRows.FlashItemRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** T18 read-only promotion risk evidence endpoint (no business-state mutation). */
@Service
public class PromotionRiskService {
    private final OpsSupport opsSupport;
    private final FlashSaleRepository flashSaleRepository;
    private final CouponRepository couponRepository;
    private final JdbcTemplate jdbcTemplate;

    public PromotionRiskService(OpsSupport opsSupport, FlashSaleRepository flashSaleRepository,
                                CouponRepository couponRepository, JdbcTemplate jdbcTemplate) {
        this.opsSupport = opsSupport;
        this.flashSaleRepository = flashSaleRepository;
        this.couponRepository = couponRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    public Map<String, Object> risk(String userId, String storeId, String activityIdRaw,
                                    String couponIdRaw, String skuIdRaw) {
        opsSupport.requireRead(userId, storeId);
        String activityId = OpsSupport.optionalUuid(activityIdRaw, "activity_id");
        String couponId = OpsSupport.optionalUuid(couponIdRaw, "coupon_id");
        String skuId = OpsSupport.optionalUuid(skuIdRaw, "sku_id");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        List<Map<String, Object>> risks = new ArrayList<>();
        if (activityId != null) {
            FlashActivityRow activity = flashSaleRepository.findActivityById(activityId)
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "秒杀活动不存在"));
            if (!storeId.equals(activity.storeId())) {
                opsSupport.crossStore(userId, activity.storeId(),
                        "flash_sale_belongs_to_other_store", "/api/ops/promotion/risk");
            }
            collectActivityRisks(activity, storeId, risks, now);
        } else if (couponId == null && skuId == null) {
            for (FlashActivityRow activity : flashSaleRepository
                    .listActivities(storeId, null, "-created_at", 200, 0)) {
                collectActivityRisks(activity, storeId, risks, now);
            }
        }
        if (couponId != null) {
            CouponRow coupon = couponRepository.findById(couponId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "优惠券不存在"));
            if (!storeId.equals(coupon.storeId())) {
                opsSupport.crossStore(userId, coupon.storeId(), "coupon_belongs_to_other_store",
                        "/api/ops/promotion/risk");
            }
            collectCouponRisks(coupon, risks, now);
        } else if (activityId == null && skuId == null) {
            for (CouponRow coupon : couponRepository.list(storeId, null, "-created_at", 200, 0)) {
                collectCouponRisks(coupon, risks, now);
            }
        }
        if (skuId != null) {
            collectSkuRisks(skuId, storeId, userId, risks);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("store_id", storeId);
        result.put("activity_id", activityId);
        result.put("coupon_id", couponId);
        result.put("sku_id", skuId);
        result.put("generated_at", OpsSupport.instant(now));
        result.put("risk_count", risks.size());
        result.put("risks", risks);
        return result;
    }

    private void collectActivityRisks(FlashActivityRow activity, String storeId,
                                      List<Map<String, Object>> risks, LocalDateTime now) {
        List<FlashItemRow> items = flashSaleRepository.listItems(activity.id());
        for (FlashItemRow item : items) {
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("activity_id", activity.id());
            evidence.put("activity_status", activity.status());
            evidence.put("activity_item_id", item.id());
            evidence.put("sku_id", item.skuId());
            evidence.put("sale_price_cents", item.salePriceCents());
            evidence.put("activity_stock", item.activityStock());
            evidence.put("remaining_stock", item.remainingStock());
            evidence.put("start_at", OpsSupport.instant(activity.startAt()));
            evidence.put("end_at", OpsSupport.instant(activity.endAt()));
            if (item.remainingStock() <= 0) {
                risks.add(risk("ACTIVITY_SOLD_OUT", "MEDIUM", storeId, evidence));
            }
            if (!activity.endAt().isAfter(now)
                    && List.of("SCHEDULED", "ACTIVE", "PAUSED").contains(activity.status())) {
                risks.add(risk("ACTIVITY_ENDED_DUE", "MEDIUM", storeId, evidence));
            }
            SkuMetrics sku = loadSkuMetrics(item.skuId(), storeId);
            if (sku != null) {
                evidence.put("sku_price_cents", sku.priceCents());
                evidence.put("sku_cost_cents", sku.costCents());
                evidence.put("inventory_available", sku.available());
                if (item.salePriceCents() > sku.priceCents()) {
                    risks.add(risk("SALE_PRICE_ABOVE_SKU_PRICE", "HIGH", storeId, evidence));
                }
                if (item.salePriceCents() < sku.costCents()) {
                    risks.add(risk("SALE_PRICE_BELOW_COST", "HIGH", storeId, evidence));
                }
                if (sku.locked() < item.remainingStock()) {
                    risks.add(risk("FLASH_LOCKED_STOCK_INCONSISTENT", "HIGH", storeId, evidence));
                }
            }
        }
    }

    private void collectCouponRisks(CouponRow coupon, List<Map<String, Object>> risks,
                                    LocalDateTime now) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("coupon_id", coupon.id());
        evidence.put("status", coupon.status());
        evidence.put("total_quantity", coupon.totalQuantity());
        evidence.put("claimed_quantity", coupon.claimedQuantity());
        evidence.put("per_user_limit", coupon.perUserLimit());
        evidence.put("threshold_cents", coupon.thresholdCents());
        evidence.put("discount_amount_cents", coupon.discountAmountCents());
        evidence.put("discount_rate_bps", coupon.discountRateBps());
        evidence.put("max_discount_cents", coupon.maxDiscountCents());
        evidence.put("use_start_at", OpsSupport.instant(coupon.useStartAt()));
        evidence.put("use_end_at", OpsSupport.instant(coupon.useEndAt()));
        if (coupon.claimedQuantity() >= coupon.totalQuantity()) {
            risks.add(risk("COUPON_FULLY_CLAIMED", "MEDIUM", coupon.storeId(), evidence));
        }
        if (!coupon.useEndAt().isAfter(now)) {
            risks.add(risk("COUPON_EXPIRED", "MEDIUM", coupon.storeId(), evidence));
        }
        if ("PERCENT_OFF".equals(coupon.couponType()) && coupon.discountRateBps() >= 8000) {
            risks.add(risk("COUPON_HIGH_DISCOUNT_RATE", "HIGH", coupon.storeId(), evidence));
        }
        if ("AMOUNT_OFF".equals(coupon.couponType()) && coupon.thresholdCents() > 0
                && coupon.discountAmountCents() >= coupon.thresholdCents()) {
            risks.add(risk("COUPON_DISCOUNT_GE_THRESHOLD", "MEDIUM", coupon.storeId(), evidence));
        }
        if (coupon.totalQuantity() > 0
                && coupon.claimedQuantity() * 10 >= coupon.totalQuantity() * 9) {
            risks.add(risk("COUPON_NEAR_DEPLETION", "LOW", coupon.storeId(), evidence));
        }
    }

    private void collectSkuRisks(String skuId, String storeId, String userId,
                                 List<Map<String, Object>> risks) {
        SkuMetrics sku = loadSkuMetrics(skuId, storeId);
        if (sku == null) {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT store_id FROM product_skus WHERE id = ?", skuId);
            if (rows.isEmpty()) {
                throw new ApiException(ErrorCode.NOT_FOUND, "SKU 不存在");
            }
            String actualStore = String.valueOf(rows.get(0).get("store_id"));
            if (!storeId.equals(actualStore)) {
                opsSupport.crossStore(userId, actualStore, "sku_belongs_to_other_store",
                        "/api/ops/promotion/risk");
            }
            throw new ApiException(ErrorCode.NOT_FOUND, "SKU 不存在");
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("sku_id", skuId);
        evidence.put("product_id", sku.productId());
        evidence.put("sku_price_cents", sku.priceCents());
        evidence.put("sku_cost_cents", sku.costCents());
        evidence.put("on_hand", sku.onHand());
        evidence.put("reserved", sku.reserved());
        evidence.put("locked", sku.locked());
        evidence.put("available", sku.available());
        if (sku.available() <= 0) {
            risks.add(risk("SKU_OUT_OF_STOCK", "HIGH", storeId, evidence));
        } else if (sku.available() <= Math.max(1L, sku.safetyStock())) {
            evidence.put("safety_stock", sku.safetyStock());
            risks.add(risk("SKU_LOW_STOCK", "MEDIUM", storeId, evidence));
        }
        if (sku.priceCents() < sku.costCents()) {
            risks.add(risk("SKU_PRICE_BELOW_COST", "HIGH", storeId, evidence));
        }
        if (sku.locked() > 0) {
            evidence.put("locked_stock_units", sku.locked());
            risks.add(risk("SKU_STOCK_LOCKED_BY_PROMOTION", "LOW", storeId, evidence));
        }
    }

    private SkuMetrics loadSkuMetrics(String skuId, String storeId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT s.product_id, s.price_cents, s.cost_cents, "
                        + "COALESCE(i.on_hand,0) AS on_hand, COALESCE(i.reserved,0) AS reserved, "
                        + "COALESCE(i.locked,0) AS locked, "
                        + "COALESCE((SELECT p.safety_stock FROM inventory_policies p "
                        + "WHERE p.store_id = s.store_id AND p.sku_id = s.id), 5) AS safety_stock "
                        + "FROM product_skus s LEFT JOIN inventory i ON i.sku_id = s.id "
                        + "WHERE s.id = ? AND s.store_id = ?", skuId, storeId);
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> row = rows.get(0);
        long onHand = num(row.get("on_hand"));
        long reserved = num(row.get("reserved"));
        long locked = num(row.get("locked"));
        return new SkuMetrics(String.valueOf(row.get("product_id")), num(row.get("price_cents")),
                num(row.get("cost_cents")), onHand, reserved, locked,
                onHand - reserved - locked, num(row.get("safety_stock")));
    }

    private static Map<String, Object> risk(String type, String severity, String storeId,
                                            Map<String, Object> evidence) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", type);
        item.put("severity", severity);
        item.put("store_id", storeId);
        item.put("evidence", evidence);
        return item;
    }

    private static long num(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }

    private record SkuMetrics(String productId, long priceCents, long costCents, long onHand,
                              long reserved, long locked, long available, long safetyStock) {
    }
}
