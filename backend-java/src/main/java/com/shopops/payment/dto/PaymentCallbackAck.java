package com.shopops.payment.dto;

public record PaymentCallbackAck(
        boolean received,
        boolean duplicate,
        String outcome,
        String callbackId,
        String orderId,
        String paymentId,
        Integer attemptNo,
        String paymentStatus,
        String orderStatus,
        String reason) {
}
