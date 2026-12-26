package com.shopops.promotion.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record FlashSaleItemResponse(
        String id,
        String activityId,
        String skuId,
        long salePriceCents,
        int activityStock,
        int remainingStock,
        int perUserLimit,
        boolean allowCoupon,
        LocalDateTime soldOutAt,
        long version,
        String skuCode,
        String productTitle,
        Object specJson) {
}
