package com.shopops.inventory.dto;

import java.time.LocalDateTime;

public record PurchaseOrderResponse(
        String id,
        String storeId,
        String skuId,
        int quantity,
        int receivedQuantity,
        String status,
        String approvalId,
        String supplier,
        LocalDateTime expectedAt,
        long version,
        LocalDateTime createdAt,
        String skuCode,
        String productTitle) {
}
