package com.shopops.aftersales.repository;

import java.time.LocalDateTime;

public final class RefundRows {
    private RefundRows() {
    }

    public record RefundRow(
            String id,
            String orderId,
            String storeId,
            String refundType,
            String status,
            String reasonCode,
            String reasonText,
            long amountCents,
            long itemRefundCents,
            long freightRefundCents,
            String approvalId,
            String requesterUserId,
            String idempotencyKey,
            String paymentRefundNo,
            String externalRefundNo,
            String callbackId,
            String failureReason,
            LocalDateTime completedAt,
            long version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    public record RefundItemRow(
            String orderItemId,
            int quantity,
            long amountCents,
            String productId,
            String skuId,
            String title,
            String specJson) {
    }

    public record OccupiedRefundItemRow(
            String refundId,
            String orderItemId,
            int quantity,
            long amountCents,
            String refundStatus) {
    }

    public record RefundItemInsert(
            String id,
            String storeId,
            String refundId,
            String orderItemId,
            int quantity,
            long amountCents) {
    }
}
