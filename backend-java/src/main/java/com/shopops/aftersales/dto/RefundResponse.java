package com.shopops.aftersales.dto;

import java.time.LocalDateTime;
import java.util.List;

public record RefundResponse(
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
        String paymentRefundNo,
        String externalRefundNo,
        String failureReason,
        LocalDateTime completedAt,
        List<RefundItemResponse> items,
        ReturnOrderResponse returnOrder,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
