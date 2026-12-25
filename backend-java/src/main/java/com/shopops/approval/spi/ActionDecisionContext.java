package com.shopops.approval.spi;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

public record ActionDecisionContext(
        String storeId,
        String approvalId,
        String actionType,
        String approvalMode,
        String actorUserId,
        String requesterUserId,
        String bizType,
        String bizId,
        Long expectedBizVersion,
        JsonNode params,
        String decisionStatus,
        String comment,
        LocalDateTime now) {
}
