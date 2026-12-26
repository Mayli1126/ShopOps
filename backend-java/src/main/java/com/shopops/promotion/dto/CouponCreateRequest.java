package com.shopops.promotion.dto;

import java.util.List;

public record CouponCreateRequest(
        String name,
        String couponType,
        Long thresholdCents,
        Long discountAmountCents,
        Integer discountRateBps,
        Long maxDiscountCents,
        String scopeType,
        List<String> scopeIdsJson,
        Integer totalQuantity,
        Integer perUserLimit,
        String claimStartAt,
        String claimEndAt,
        String useStartAt,
        String useEndAt) {
}
