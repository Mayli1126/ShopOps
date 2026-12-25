package com.shopops.catalog.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record OpsProductSummaryResponse(
        String id,
        String storeId,
        String spuCode,
        String categoryId,
        String title,
        String brand,
        String description,
        JsonNode sellingPointsJson,
        JsonNode imagesJson,
        String status,
        int currentVersionNo,
        String complianceStatus,
        String riskLevel,
        long version,
        Long minPriceCents,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
