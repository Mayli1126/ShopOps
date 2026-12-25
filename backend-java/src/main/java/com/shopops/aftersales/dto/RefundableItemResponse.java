package com.shopops.aftersales.dto;

public record RefundableItemResponse(
        String orderItemId,
        Integer quantity,
        long refundableCents) {
}
