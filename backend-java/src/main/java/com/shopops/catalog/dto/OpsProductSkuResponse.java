package com.shopops.catalog.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record OpsProductSkuResponse(
        String id,
        String storeId,
        String productId,
        String skuCode,
        JsonNode specJson,
        long priceCents,
        long costCents,
        String status,
        long version,
        long available) {
}
