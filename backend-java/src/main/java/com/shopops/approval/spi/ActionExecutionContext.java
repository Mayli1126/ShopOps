package com.shopops.approval.spi;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

public record ActionExecutionContext(
        String storeId,
        String approvalId,
        String actionType,
        String approvalMode,
        String bizType,
        String bizId,
        String requesterUserId,
        String actorUserId,
        Long expectedBizVersion,
        int attempt,
        JsonNode params,
        LocalDateTime now) {
}
