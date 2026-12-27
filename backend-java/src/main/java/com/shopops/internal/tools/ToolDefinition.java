package com.shopops.internal.tools;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

public record ToolDefinition(
        String name,
        String version,
        String description,
        String handler,
        String accessType,
        String riskLevel,
        List<String> requiredRoles,
        String hitlMode,
        String actionType,
        long timeoutMs,
        boolean idempotencyRequired,
        List<String> errorTypes,
        JsonNode inputSchema,
        JsonNode outputSchema) {

    public boolean javaHandler() {
        return "JAVA".equals(handler);
    }
}
