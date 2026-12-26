package com.shopops.anomaly.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

public record AnomalyActionResponse(
        String id,
        String ticketId,
        String storeId,
        String actionType,
        JsonNode paramsJson,
        String status,
        String approvalId,
        JsonNode resultJson,
        LocalDateTime executedAt) {
}
