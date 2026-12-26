package com.shopops.anomaly.repository;

import java.time.LocalDateTime;

public final class AnomalyRows {
    private AnomalyRows() {
    }

    public record TicketRow(String id, String storeId, String anomalyType, String scopeType,
                            String scopeId, String orderId, String riskLevel, String priority,
                            String status, String activeKey, String evidenceJson, String planJson,
                            LocalDateTime firstDetectedAt, LocalDateTime lastDetectedAt,
                            LocalDateTime closedAt, String closeReason, long version,
                            LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record ActionRow(String id, String ticketId, String storeId, String actionType,
                            String paramsJson, String status, String approvalId, String resultJson,
                            String createdBy, LocalDateTime executedAt, long version,
                            LocalDateTime createdAt, LocalDateTime updatedAt) {
    }
}
