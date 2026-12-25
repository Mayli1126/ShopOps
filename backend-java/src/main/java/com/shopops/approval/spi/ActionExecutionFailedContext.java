package com.shopops.approval.spi;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

public record ActionExecutionFailedContext(
        String storeId,
        String approvalId,
        String actionType,
        String approvalMode,
        String bizType,
        String bizId,
        String requesterUserId,
        JsonNode params,
        Long expectedBizVersion,
        String errorType,
        String errorMessage,
        LocalDateTime now) {
}
