package com.shopops.approval.dto;

import com.fasterxml.jackson.databind.JsonNode;

public record ActionProposalRequest(
        String actionType,
        String approvalMode,
        JsonNode params,
        String summary,
        JsonNode evidence) {
}
