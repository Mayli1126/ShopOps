package com.shopops.order.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record CheckoutPreviewItem(
        String cartItemId,
        String productId,
        String skuId,
        String title,
        JsonNode specJson,
        String imageUrl,
        long unitPriceCents,
        int quantity,
        long lineAmountCents,
        long discountShareCents,
        long available,
        boolean valid,
        String invalidReason) {
}
