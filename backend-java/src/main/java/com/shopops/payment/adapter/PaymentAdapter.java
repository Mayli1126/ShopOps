package com.shopops.payment.adapter;

/**
 * T09 payment provider adapter. v1 uses the Mock adapter; real providers can replace it via
 * configuration/Profile while preserving D5 signature, amount/order/attempt validation and
 * idempotency semantics. T12 refund callbacks extend through RefundCallbackExtension.
 */
public interface PaymentAdapter {
    String provider();

    PaymentCreation createPayment(PaymentCreateCommand command);

    /**
     * Verifies D5 HMAC-SHA256 over "{timestamp}.{callback_id}.{raw_body}" using the exact raw body
     * bytes. Implementations never log the secret, signature or raw body.
     */
    boolean verifyCallbackSignature(String timestamp, String callbackId, byte[] rawBody,
                                    String signature);

    /** T12 refund initiation; providers that do not support refunds fail explicitly. */
    default PaymentRefundCreation createRefund(PaymentRefundCreateCommand command) {
        throw new UnsupportedOperationException("Refund is not supported by provider " + provider());
    }

    record PaymentCreateCommand(String orderId, long amountCents, int attemptNo, String channel) {
    }

    record PaymentCreation(String providerPaymentNo, String status) {
    }

    record PaymentRefundCreateCommand(String refundId, String orderId, long amountCents,
                                      String reason) {
    }

    record PaymentRefundCreation(String paymentRefundNo, String status) {
    }
}
