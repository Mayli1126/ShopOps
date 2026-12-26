package com.shopops.promotion.dto;

public record CouponUpdateRequest(
        String name,
        Long thresholdCents,
        Long discountAmountCents,
        Integer discountRateBps,
        Integer totalQuantity,
        Integer perUserLimit,
        String claimStartAt,
        String claimEndAt,
        String useStartAt,
        String useEndAt,
        Long expectedVersion) {
}
