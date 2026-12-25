package com.shopops.aftersales.repository;

import java.time.LocalDateTime;

public final class ReturnOrderRows {
    private ReturnOrderRows() {
    }

    public record ReturnOrderRow(
            String id,
            String refundId,
            String storeId,
            String orderId,
            String trackingNo,
            String status,
            LocalDateTime shippedAt,
            LocalDateTime receivedAt,
            String inspectionResult,
            String inspectedBy,
            LocalDateTime inspectedAt,
            String notes,
            long version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }
}
