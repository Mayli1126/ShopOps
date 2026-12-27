package com.shopops.internal.dto;

import com.fasterxml.jackson.databind.JsonNode;

public record ToolInvokeRequest(
        String toolName,
        JsonNode args,
        String runId,
        String stepId,
        String callId,
        String idempotencyKey) {
}
