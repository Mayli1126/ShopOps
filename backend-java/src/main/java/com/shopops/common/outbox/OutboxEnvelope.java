package com.shopops.common.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/** Exact 9-field ShopOpsEventEnvelope from specs/events/events.json. */
public record OutboxEnvelope(
        String eventId,
        String eventType,
        String occurredAt,
        String traceId,
        String storeId,
        String aggregateType,
        String aggregateId,
        long aggregateVersion,
        Map<String, Object> payload) {

    public static final String ZERO_UUID = "00000000-0000-0000-0000-000000000000";

    public static OutboxEnvelope from(OutboxEventRow row, ObjectMapper objectMapper) {
        LocalDateTime created = row.createdAt() == null
                ? LocalDateTime.now(ZoneOffset.UTC) : row.createdAt();
        String occurredAt = DateTimeFormatter.ISO_INSTANT.format(created.toInstant(ZoneOffset.UTC));
        String traceId = row.traceId() == null || row.traceId().isBlank()
                ? row.eventId() : row.traceId();
        String storeId = row.storeId() == null || row.storeId().isBlank()
                ? ZERO_UUID : row.storeId();
        Map<String, Object> payload = new LinkedHashMap<>();
        if (row.payloadJson() != null && !row.payloadJson().isBlank()) {
            try {
                JsonNode node = objectMapper.readTree(row.payloadJson());
                if (node != null && node.isObject()) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> converted = objectMapper.convertValue(node, Map.class);
                    payload.putAll(converted);
                }
            } catch (Exception ex) {
                throw new IllegalStateException("Outbox payload_json is not valid JSON object", ex);
            }
        }
        return new OutboxEnvelope(row.eventId(), row.eventType(), occurredAt, traceId, storeId,
                row.aggregateType(), row.aggregateId(), row.aggregateVersion(), payload);
    }

    /** Ordered map with exactly the nine contract fields. */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("event_id", eventId);
        map.put("event_type", eventType);
        map.put("occurred_at", occurredAt);
        map.put("trace_id", traceId);
        map.put("store_id", storeId);
        map.put("aggregate_type", aggregateType);
        map.put("aggregate_id", aggregateId);
        map.put("aggregate_version", aggregateVersion);
        map.put("payload", payload);
        return map;
    }
}
