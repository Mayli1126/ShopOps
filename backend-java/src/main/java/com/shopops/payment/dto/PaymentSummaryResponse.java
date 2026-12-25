package com.shopops.payment.dto;

import java.time.LocalDateTime;

/** Safe payment summary for Order.latest_payment (D22 PaymentSummary schema). */
public record PaymentSummaryResponse(
        String id,
        String orderId,
        long amountCents,
        int attemptNo,
        String status,
        String channel,
        LocalDateTime paidAt,
        MockPaymentInfo mockPayment) {
}
