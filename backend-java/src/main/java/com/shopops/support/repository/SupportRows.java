package com.shopops.support.repository;

import java.time.LocalDateTime;

public final class SupportRows {
    private SupportRows() {
    }

    public record TicketRow(String id, String storeId, String userId, String orderId,
                            String intent, String priority, String status, String assigneeId,
                            String channel, String lastAgentRunId, LocalDateTime closedAt,
                            long version, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record MessageRow(String id, String ticketId, String storeId, String senderType,
                             String senderId, String content, String citationsJson, String status,
                             String runId, LocalDateTime sentAt, LocalDateTime createdAt,
                             LocalDateTime updatedAt) {
    }

    public record NotificationRow(String id, String storeId, String userId, String audience,
                                  String notificationType, String title, String content,
                                  String payloadJson, String status, LocalDateTime readAt,
                                  LocalDateTime createdAt, LocalDateTime updatedAt) {
    }
}
