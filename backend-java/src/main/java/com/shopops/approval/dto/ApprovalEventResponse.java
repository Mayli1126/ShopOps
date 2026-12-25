package com.shopops.approval.dto;

import java.time.LocalDateTime;

public record ApprovalEventResponse(
        String id,
        String approvalId,
        String eventType,
        String actorId,
        String comment,
        LocalDateTime createdAt,
        String actorName) {
}
