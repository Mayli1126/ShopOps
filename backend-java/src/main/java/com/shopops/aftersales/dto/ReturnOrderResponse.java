package com.shopops.aftersales.dto;

import java.time.LocalDateTime;

public record ReturnOrderResponse(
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
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
