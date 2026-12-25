package com.shopops.payment.adapter;

import com.shopops.payment.config.PaymentProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Deterministic v1 Mock payment adapter. Payment creation returns a synthetic provider payment
 * number; callback verification uses real D5 HMAC-SHA256 with the configured test/dev secret.
 */
@Component
@ConditionalOnProperty(prefix = "shopops.payment", name = "adapter",
        havingValue = "mock", matchIfMissing = true)
public class MockPaymentAdapter implements PaymentAdapter {
    public static final String PROVIDER = "mock";
    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private final PaymentProperties paymentProperties;

    public MockPaymentAdapter(PaymentProperties paymentProperties) {
        this.paymentProperties = paymentProperties;
        String secret = secret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("shopops.payment.mock.secret must not be blank");
        }
    }

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public PaymentCreation createPayment(PaymentCreateCommand command) {
        String providerPaymentNo = "MOCKPAY-" + command.orderId() + "-" + command.attemptNo();
        return new PaymentCreation(providerPaymentNo, "PENDING");
    }

    @Override
    public PaymentRefundCreation createRefund(PaymentRefundCreateCommand command) {
        return new PaymentRefundCreation("MOCKREFUND-" + command.refundId(), "REFUNDING");
    }

    @Override
    public boolean verifyCallbackSignature(String timestamp, String callbackId, byte[] rawBody,
                                           String signature) {
        if (timestamp == null || timestamp.isBlank() || callbackId == null || callbackId.isBlank()
                || signature == null || signature.isBlank()) {
            return false;
        }
        String normalized = signature.trim();
        if (normalized.regionMatches(true, 0, "sha256=", 0, 7)) {
            normalized = normalized.substring(7).trim();
        }
        if (normalized.isEmpty() || normalized.length() > 128) {
            return false;
        }
        String expected = signCallback(timestamp, callbackId, rawBody == null ? new byte[0] : rawBody);
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                normalized.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
    }

    /** Used only by the dev/test-only mock trigger; never exposed over HTTP or logged. */
    public String signCallback(String timestamp, String callbackId, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret().getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            mac.update((timestamp + "." + callbackId + ".").getBytes(StandardCharsets.UTF_8));
            mac.update(rawBody == null ? new byte[0] : rawBody);
            return HexFormat.of().formatHex(mac.doFinal());
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to compute mock callback signature");
        }
    }

    private String secret() {
        return paymentProperties.getMock() == null ? null : paymentProperties.getMock().getSecret();
    }
}
