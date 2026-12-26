package com.shopops.audit.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

public record AuditLogResponse(
        String id,
        String storeId,
        String actorType,
        String actorId,
        String source,
        String bizType,
        String bizId,
        String action,
        JsonNode beforeJson,
        JsonNode afterJson,
        String approvalId,
        String runId,
        String traceId,
        LocalDateTime createdAt) {
}
