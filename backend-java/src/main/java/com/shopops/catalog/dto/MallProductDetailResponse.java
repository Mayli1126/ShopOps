package com.shopops.catalog.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record MallProductDetailResponse(
        String id,
        String storeId,
        String categoryId,
        String title,
        String brand,
        String description,
        JsonNode sellingPointsJson,
        JsonNode imagesJson,
        String status,
        Long minPriceCents,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        List<MallProductSkuResponse> skus) {
}
