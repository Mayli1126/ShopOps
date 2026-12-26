package com.shopops.promotion.dto;

public record FlashSaleItemInput(String skuId, Long salePriceCents, Integer activityStock,
                                 Integer perUserLimit, Boolean allowCoupon) {
}
