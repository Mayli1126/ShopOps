package com.shopops.approval.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.approval.dto.ApprovalDecisionResponse;
import com.shopops.approval.dto.ApprovalEventResponse;
import com.shopops.approval.dto.ApprovalResponse;
import com.shopops.approval.repository.ApprovalRows.ApprovalEventRow;
import com.shopops.approval.repository.ApprovalRows.ApprovalRow;
import org.springframework.stereotype.Component;

/**
 * Maps approval rows to D21 responses, applying read-only sanitization to params/evidence/summary/
 * comments/execution result. Raw DB values are never mutated.
 */
@Component
public class ApprovalViewMapper {
    private final ObjectMapper objectMapper;
    private final ApprovalSanitizer sanitizer;

    public ApprovalViewMapper(ObjectMapper objectMapper, ApprovalSanitizer sanitizer) {
        this.objectMapper = objectMapper;
        this.sanitizer = sanitizer;
    }

    public ApprovalResponse toResponse(ApprovalRow row) {
        return new ApprovalResponse(
                row.id(),
                row.storeId(),
                row.approvalMode(),
                row.actionType(),
                row.bizType(),
                row.bizId(),
                row.expectedBizVersion(),
                sanitizeJson(row.paramsJson()),
                row.paramsHash(),
                row.requestKey(),
                row.riskLevel(),
                sanitizer.sanitizeText(row.summary(), 512),
                sanitizeJson(row.evidenceJson()),
                row.requesterUserId(),
                row.requesterName(),
                row.agentRunId(),
                row.checkpointId(),
                row.status(),
                row.expiresAt(),
                row.decidedBy(),
                row.decidedByName(),
                row.decidedAt(),
                sanitizer.sanitizeText(row.decisionComment(), 1024),
                row.executionAttempts(),
                row.executionErrorType(),
                row.executionErrorMessage() == null ? null : sanitizer.sanitizeText(row.executionErrorMessage(), 1024),
                sanitizeJson(row.executionResultJson()),
                row.executedAt(),
                row.consumedAt(),
                row.version(),
                row.createdAt(),
                row.updatedAt());
    }

    public ApprovalEventResponse toEventResponse(ApprovalEventRow row) {
        return new ApprovalEventResponse(
                row.id(),
                row.approvalId(),
                row.eventType(),
                row.actorId(),
                sanitizer.sanitizeText(row.comment()),
                row.createdAt(),
                row.actorName());
    }

    public ApprovalDecisionResponse toDecisionResponse(ApprovalRow row) {
        boolean executed = "EXECUTED".equals(row.status()) && row.consumedAt() != null;
        return new ApprovalDecisionResponse(
                row.id(),
                row.status(),
                executed,
                sanitizeJson(row.executionResultJson()));
    }

    public JsonNode readJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            return null;
        }
    }

    private JsonNode sanitizeJson(String json) {
        JsonNode node = readJson(json);
        return node == null ? null : sanitizer.sanitizeJson(node);
    }
}
