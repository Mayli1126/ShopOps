package com.shopops.approval.repository;

import java.time.LocalDateTime;

public final class ApprovalRows {
    private ApprovalRows() {
    }

    public record ApprovalRow(
            String id,
            String storeId,
            String approvalMode,
            String actionType,
            String bizType,
            String bizId,
            Long expectedBizVersion,
            String paramsJson,
            String paramsHash,
            String requestKey,
            String riskLevel,
            String summary,
            String evidenceJson,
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
            String executionResultJson,
            LocalDateTime executedAt,
            LocalDateTime consumedAt,
            long version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    public record ApprovalEventRow(
            String id,
            String storeId,
            String approvalId,
            String eventType,
            String actorId,
            String actorName,
            String comment,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }
}
