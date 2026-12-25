package com.shopops.catalog.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProductVersionResponse(
        String id,
        String productId,
        int versionNo,
        JsonNode snapshotJson,
        JsonNode complianceJson,
        String operatorId,
        String source,
        LocalDateTime createdAt) {
}
