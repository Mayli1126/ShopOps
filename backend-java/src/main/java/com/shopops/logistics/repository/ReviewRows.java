package com.shopops.logistics.repository;

import java.time.LocalDateTime;

public final class ReviewRows {
    private ReviewRows() {
    }

    public record ReviewRow(
            String id,
            String storeId,
            String orderId,
            String orderItemId,
            String productId,
            String skuId,
            String userId,
            int rating,
            String content,
            String imagesJson,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }
}
