package com.shopops.promotion.dto;

import java.time.LocalDateTime;

public record FlashSaleRecordResponse(
        String id,
        String storeId,
        String activityId,
        String activityItemId,
        String userId,
        int quantity,
        String status,
        String orderId,
        String idempotencyKey,
        LocalDateTime createdAt) {
}
