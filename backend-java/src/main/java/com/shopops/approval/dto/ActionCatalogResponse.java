package com.shopops.approval.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

public record ActionCatalogResponse(
        List<Item> actions,
        List<DirectItem> directActions) {

    public record Item(
            String actionType,
            String mode,
            List<String> requiredRoles,
            String bizType,
            boolean humanDirectAllowed,
            String riskLevel,
            JsonNode paramsSchema,
            List<String> prehookInjectedFields,
            JsonNode pendingObjectState,
            boolean executorAvailable) {
    }

    public record DirectItem(
            String id,
            String kind,
            String description,
            List<String> requiredRoles,
            String sourceClause) {
    }
}
