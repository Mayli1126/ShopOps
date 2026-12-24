package com.shopops.common.outbox;

public record OutboxEventCommand(
        String eventId,
        String eventType,
        String storeId,
        String aggregateType,
        String aggregateId,
        Long aggregateVersion,
        Object payload,
        String traceId) {
}
