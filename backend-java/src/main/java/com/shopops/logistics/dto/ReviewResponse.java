package com.shopops.logistics.dto;

import java.util.List;

public record ReviewResponse(
        String id,
        String orderItemId,
        String productId,
        String skuId,
        String userId,
        int rating,
        String content,
        List<String> imagesJson,
        String status,
        String orderId,
        String storeId,
        String createdAt,
        String updatedAt) {
}
