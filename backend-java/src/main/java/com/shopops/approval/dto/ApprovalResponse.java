package com.shopops.approval.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

public record ApprovalResponse(
        String id,
        String storeId,
        String approvalMode,
        String actionType,
        String bizType,
        String bizId,
        Long expectedBizVersion,
        JsonNode paramsJson,
        String paramsHash,
        String requestKey,
        String riskLevel,
        String summary,
        JsonNode evidenceJson,
        String requesterUserId,
        String requesterName,
        String agentRunId,
        String checkpointId,
        String status,
        LocalDateTime expiresAt,
        String decidedBy,
        String decidedByName,
        LocalDateTime decidedAt,
        String decisionComment,
        int executionAttempts,
        String executionErrorType,
        String executionErrorMessage,
        JsonNode executionResultJson,
        LocalDateTime executedAt,
        LocalDateTime consumedAt,
        long version,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
