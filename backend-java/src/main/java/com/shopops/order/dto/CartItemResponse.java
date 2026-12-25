package com.shopops.order.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record CartItemResponse(
        String id,
        String cartId,
        String storeId,
        String skuId,
        int quantity,
        boolean selected,
        boolean valid,
        String invalidReason,
        String productId,
        String title,
        JsonNode specJson,
        String imageUrl,
        Long unitPriceCents,
        Long lineAmountCents,
        Long available,
        String productStatus) {
}
