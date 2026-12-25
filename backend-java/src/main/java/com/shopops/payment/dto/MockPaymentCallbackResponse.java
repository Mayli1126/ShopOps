package com.shopops.payment.dto;

public record MockPaymentCallbackResponse(
        String callbackId,
        String orderId,
        String paymentId,
        int attemptNo,
        String paymentStatus,
        String orderStatus,
        String outcome,
        String reason) {
}
