package com.shopops.logistics.repository;

import java.time.LocalDateTime;

public final class LogisticsRows {
    private LogisticsRows() {
    }

    public record LogisticsRow(
            String id,
            String storeId,
            String orderId,
            String shipmentType,
            String reshipmentId,
            String trackingNo,
            String carrier,
            String status,
            LocalDateTime shippedAt,
            LocalDateTime deliveredAt,
            long version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    public record LogisticsEventRow(
            String id,
            String storeId,
            String logisticsId,
            String eventCode,
            String description,
            LocalDateTime eventTime,
            String externalEventId,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }
}
