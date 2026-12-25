package com.shopops.logistics.dto;

import java.util.List;

public record LogisticsResponse(
        String id,
        String storeId,
        String orderId,
        String shipmentType,
        String reshipmentId,
        String trackingNo,
        String carrier,
        String status,
        String shippedAt,
        String deliveredAt,
        List<LogisticsEventResponse> events,
        String createdAt,
        String updatedAt,
        MockLogisticsInfo mockLogistics) {
}
