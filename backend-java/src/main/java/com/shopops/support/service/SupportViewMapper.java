package com.shopops.support.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.support.dto.NotificationResponse;
import com.shopops.support.dto.SupportMessageResponse;
import com.shopops.support.dto.SupportTicketResponse;
import com.shopops.support.repository.SupportRows.MessageRow;
import com.shopops.support.repository.SupportRows.NotificationRow;
import com.shopops.support.repository.SupportRows.TicketRow;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class SupportViewMapper {
    private final ObjectMapper objectMapper;

    public SupportViewMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public SupportMessageResponse toMessage(MessageRow row) {
        return new SupportMessageResponse(row.id(), row.ticketId(), row.senderType(),
                row.senderId(), row.content(), parseCitations(row.citationsJson()), row.status(),
                row.runId(), row.sentAt());
    }

    public SupportTicketResponse toTicket(TicketRow row, List<MessageRow> messages) {
        List<SupportMessageResponse> mapped = messages.stream().map(this::toMessage).toList();
        return new SupportTicketResponse(row.id(), row.storeId(), row.userId(), row.orderId(),
                row.intent(), row.priority(), row.status(), row.assigneeId(), row.channel(),
                row.lastAgentRunId(), row.closedAt(), mapped, row.version());
    }

    public NotificationResponse toNotification(NotificationRow row) {
        JsonNode payload = parseObject(row.payloadJson());
        return new NotificationResponse(row.id(), row.storeId(), row.userId(), row.audience(),
                row.notificationType(), row.title(), row.content(), payload, row.status(),
                row.readAt(), row.createdAt());
    }

    public String jsonString(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception ex) {
            return null;
        }
    }

    private JsonNode parseCitations(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null && node.isArray() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private JsonNode parseObject(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null && node.isObject() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }
}
