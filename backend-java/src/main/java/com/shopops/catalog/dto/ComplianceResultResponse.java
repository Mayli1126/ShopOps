package com.shopops.catalog.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ComplianceResultResponse(
        String productId,
        int versionNo,
        String status,
        JsonNode issues,
        String checkerVersion,
        LocalDateTime checkedAt) {
}
