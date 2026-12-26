package com.shopops.promotion.repository;

import java.time.LocalDateTime;

/** Internal JDBC row records for T18 promotion persistence. */
public final class PromotionRows {
    private PromotionRows() {
    }

    public record FlashActivityRow(String id, String storeId, String name, String status,
                                   LocalDateTime startAt, LocalDateTime endAt, String approvalId,
                                   long version, String createdBy, LocalDateTime createdAt,
                                   LocalDateTime updatedAt) {
    }

    public record FlashItemRow(String id, String activityId, String storeId, String skuId,
                               long salePriceCents, int activityStock, int remainingStock,
                               int perUserLimit, boolean allowCoupon, LocalDateTime soldOutAt,
                               long version) {
    }

    public record FlashRecordRow(String id, String storeId, String activityId,
                                 String activityItemId, String userId, int quantity, String status,
                                 String orderId, String idempotencyKey, long version,
                                 LocalDateTime createdAt) {
    }

    public record CouponRow(String id, String storeId, String name, String couponType,
                            long thresholdCents, long discountAmountCents, int discountRateBps,
                            Long maxDiscountCents, String scopeType, String scopeIdsJson,
                            int totalQuantity, int claimedQuantity, int perUserLimit,
                            LocalDateTime claimStartAt, LocalDateTime claimEndAt,
                            LocalDateTime useStartAt, LocalDateTime useEndAt, String status,
                            String approvalId, long version, String createdBy,
                            LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record UserCouponRow(String id, String storeId, String couponId, String userId,
                                int claimNo, String status, LocalDateTime claimedAt,
                                String lockedOrderId, String usedOrderId, LocalDateTime usedAt,
                                LocalDateTime expireAt, long version) {
    }

    public record CouponUsageRow(String id, String storeId, String userCouponId, String orderId,
                                 String status, long discountCents, String idempotencyKey) {
    }
}
