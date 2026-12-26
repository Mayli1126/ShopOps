package com.shopops.support.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

public record NotificationResponse(
        String id,
        String storeId,
        String userId,
        String audience,
        String notificationType,
        String title,
        String content,
        JsonNode payloadJson,
        String status,
        LocalDateTime readAt,
        LocalDateTime createdAt) {
}
