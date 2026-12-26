package com.shopops.ad.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDate;

public record AdFindingResponse(
        String id,
        String storeId,
        String campaignId,
        String anomalyType,
        LocalDate statDate,
        String severity,
        JsonNode evidenceJson,
        String status) {
}
