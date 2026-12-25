package com.shopops.order.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record CheckoutPreviewResponse(
        long totalItemCents,
        long discountCents,
        long freightCents,
        long payableCents,
        List<CheckoutPreviewItem> items,
        String couponId,
        String addressId) {
}
