package com.shopops.approval.dto;

import com.fasterxml.jackson.databind.JsonNode;

public record ApprovalDecisionResponse(
        String approvalId,
        String status,
        boolean executed,
        JsonNode executionResult) {
}
