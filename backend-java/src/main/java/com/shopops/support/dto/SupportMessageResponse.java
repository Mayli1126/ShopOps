package com.shopops.support.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

public record SupportMessageResponse(
        String id,
        String ticketId,
        String senderType,
        String senderId,
        String content,
        JsonNode citationsJson,
        String status,
        String runId,
        LocalDateTime sentAt) {
}
