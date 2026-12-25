package com.shopops.payment.service;

import java.time.Instant;

/** Signature-verified and structurally validated payment callback (raw body is not retained). */
public record VerifiedPaymentCallback(
        String provider,
        String callbackId,
        String eventId,
        String eventType,
        Instant occurredAt,
        String orderId,
        int attemptNo,
        long amountCents,
        String paymentId,
        String externalPaymentNo,
        String failureReason) {

    public boolean success() {
        return "payment.succeeded".equals(eventType);
    }
}
