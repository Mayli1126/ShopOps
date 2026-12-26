package com.shopops.promotion.dto;

import java.time.LocalDateTime;

public record UserCouponResponse(
        String id,
        String storeId,
        String couponId,
        String userId,
        int claimNo,
        String status,
        LocalDateTime claimedAt,
        String lockedOrderId,
        String usedOrderId,
        LocalDateTime usedAt,
        LocalDateTime expireAt) {
}
