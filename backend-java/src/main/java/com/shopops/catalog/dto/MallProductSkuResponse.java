package com.shopops.catalog.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record MallProductSkuResponse(
        String id,
        String productId,
        String skuCode,
        JsonNode specJson,
        long priceCents,
        String status,
        long available) {
}
