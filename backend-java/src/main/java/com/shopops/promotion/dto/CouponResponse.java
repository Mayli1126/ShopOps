package com.shopops.promotion.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record CouponResponse(
        String id,
        String storeId,
        String name,
        String couponType,
        long thresholdCents,
        long discountAmountCents,
        int discountRateBps,
        Long maxDiscountCents,
        String scopeType,
        List<String> scopeIdsJson,
        int totalQuantity,
        int claimedQuantity,
        int perUserLimit,
        LocalDateTime claimStartAt,
        LocalDateTime claimEndAt,
        LocalDateTime useStartAt,
        LocalDateTime useEndAt,
        String status,
        String approvalId,
        long version,
        Map<String, Object> statistics,
        Map<String, Object> stats,
        Integer usedQuantity,
        Integer lockedQuantity,
        Long usedAmountCents) {
}
