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
        String reason,
        String refundId,
        String refundStatus) {

    /** Backward-compatible constructor for payment callbacks. */
    public PaymentCallbackAck(boolean received, boolean duplicate, String outcome,
                              String callbackId, String orderId, String paymentId,
                              Integer attemptNo, String paymentStatus, String orderStatus,
                              String reason) {
        this(received, duplicate, outcome, callbackId, orderId, paymentId, attemptNo,
                paymentStatus, orderStatus, reason, null, null);
    }
}
