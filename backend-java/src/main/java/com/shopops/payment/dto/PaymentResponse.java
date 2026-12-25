package com.shopops.payment.dto;

import java.time.LocalDateTime;

/** Full payment response (D22 Payment schema); null optional fields are serialized explicitly. */
public record PaymentResponse(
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
        LocalDateTime paidAt,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        MockPaymentInfo mockPayment) {
}
