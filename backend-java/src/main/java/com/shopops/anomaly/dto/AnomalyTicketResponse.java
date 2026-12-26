package com.shopops.anomaly.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.util.List;

public record AnomalyTicketResponse(
        String id,
        String storeId,
        String anomalyType,
        String scopeType,
        String scopeId,
        String orderId,
        String riskLevel,
        String priority,
        String status,
        JsonNode evidenceJson,
        JsonNode planJson,
        LocalDateTime firstDetectedAt,
        LocalDateTime lastDetectedAt,
        LocalDateTime closedAt,
        String closeReason,
        long version,
        List<AnomalyActionResponse> actions) {
}
