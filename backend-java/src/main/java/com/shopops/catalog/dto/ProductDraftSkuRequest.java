package com.shopops.catalog.dto;

import com.fasterxml.jackson.databind.JsonNode;

public record ProductDraftSkuRequest(
        String skuId,
        String skuCode,
        JsonNode spec,
        Long priceCents,
        Long costCents,
        Boolean active) {
}
