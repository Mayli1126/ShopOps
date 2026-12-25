package com.shopops.aftersales.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;
import java.util.List;

/** Read-only Order.refunds projection; full refund workflow is T12. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RefundSummaryResponse(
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
        String failureReason,
        LocalDateTime completedAt,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        List<Object> items,
        Object returnOrder) {
}
