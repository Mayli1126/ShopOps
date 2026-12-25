package com.shopops.logistics.dto;

/** Public logistics trace event (D23: external_event_id is never exposed). */
public record LogisticsEventResponse(
        String id,
        String logisticsId,
        String eventCode,
        String description,
        String eventTime,
        String createdAt) {
}
