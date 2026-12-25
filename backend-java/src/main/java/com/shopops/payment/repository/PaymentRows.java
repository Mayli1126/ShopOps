package com.shopops.payment.repository;

import java.time.LocalDateTime;

public final class PaymentRows {
    private PaymentRows() {
    }

    public record PaymentRow(
            String id,
            String orderId,
            String storeId,
            String userId,
            long amountCents,
            int attemptNo,
            String status,
            String channel,
            String externalPaymentNo,
            String callbackId,
            String idempotencyKey,
            LocalDateTime paidAt,
            long version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }
}
