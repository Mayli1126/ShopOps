package com.shopops.aftersales.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record RefundItemResponse(
        String orderItemId,
        int quantity,
        long amountCents,
        String productId,
        String skuId,
        String title,
        JsonNode specJson) {
}
