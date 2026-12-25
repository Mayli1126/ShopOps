package com.shopops.catalog.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Product base fields plus OpsProductDetail extras (compliance/current_approval, nullable per D19).
 * Default Jackson serialization keeps nullable optional keys visible.
 */
public record OpsProductDetailResponse(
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
        List<OpsProductSkuResponse> skus,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        Object compliance,
        Object currentApproval) {
}
