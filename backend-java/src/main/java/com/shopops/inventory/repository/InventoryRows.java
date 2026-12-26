package com.shopops.inventory.repository;

import java.time.LocalDateTime;

public final class InventoryRows {
    private InventoryRows() {
    }

    public record InventoryRow(
            String id,
            String storeId,
            String skuId,
            long onHand,
            long reserved,
            long locked,
            long version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            String skuCode,
            String productId,
            String productTitle,
            String specJson,
            String skuStatus,
            LocalDateTime skuDeletedAt) {
    }

    public record AlertRow(
            String id,
            String storeId,
            String skuId,
            String alertType,
            String status,
            String severity,
            String evidenceJson,
            String activeKey,
            LocalDateTime openedAt,
            LocalDateTime acknowledgedAt,
            LocalDateTime closedAt,
            String closeReason,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    public record PolicyRow(
            String id,
            String storeId,
            String skuId,
            int safetyStock,
            int leadTimeDays,
            int safetyCoverDays,
            int nearStockoutDays,
            int slowMovingDays,
            int slowMovingMinAvailable,
            long version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    public record PurchaseOrderRow(
            String id,
            String storeId,
            String skuId,
            int quantity,
            int receivedQuantity,
            String status,
            String approvalId,
            String supplier,
            LocalDateTime expectedAt,
            String createdBy,
            long version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            String skuCode,
            String productTitle) {
    }
}
