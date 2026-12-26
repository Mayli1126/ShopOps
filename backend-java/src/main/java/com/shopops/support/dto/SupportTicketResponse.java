package com.shopops.support.dto;

import java.time.LocalDateTime;
import java.util.List;

public record SupportTicketResponse(
        String id,
        String storeId,
        String userId,
        String orderId,
        String intent,
        String priority,
        String status,
        String assigneeId,
        String channel,
        String lastAgentRunId,
        LocalDateTime closedAt,
        List<SupportMessageResponse> messages,
        long version) {
}
