package com.shopops.common.outbox;

import java.time.LocalDateTime;

public record OutboxEventRow(
        String id,
        String eventId,
        String eventType,
        String storeId,
        String aggregateType,
        String aggregateId,
        long aggregateVersion,
        String traceId,
        String payloadJson,
        String status,
        int retryCount,
        LocalDateTime nextAttemptAt,
        String lastError,
        LocalDateTime publishedAt,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
