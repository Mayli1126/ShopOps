package com.shopops.logistics.adapter;

import com.shopops.logistics.config.LogisticsProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

/** Deterministic v1 Mock logistics adapter with real D5 HMAC-SHA256 callback verification. */
@Component
@ConditionalOnProperty(prefix = "shopops.logistics", name = "adapter",
        havingValue = "mock", matchIfMissing = true)
public class MockLogisticsAdapter implements LogisticsAdapter {
    public static final String PROVIDER = "mock";
    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private final LogisticsProperties properties;

    public MockLogisticsAdapter(LogisticsProperties properties) {
        this.properties = properties;
    }

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public ShipmentCreation createShipment(ShipmentCreateCommand command) {
        return new ShipmentCreation("MOCKTRACK-" + command.orderId(), "CREATED");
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
        String secret = secret();
        if (secret == null || secret.isBlank()) {
            return false;
        }
        String expected = signCallback(timestamp, callbackId, rawBody == null ? new byte[0] : rawBody);
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                normalized.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
    }

    /** Used only by the dev/test-only mock event trigger; never returned over HTTP or logged. */
    public String signCallback(String timestamp, String callbackId, byte[] rawBody) {
        String secret = secret();
        if (secret == null || secret.isBlank()) {
            return "";
        }
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            mac.update((timestamp + "." + callbackId + ".").getBytes(StandardCharsets.UTF_8));
            mac.update(rawBody == null ? new byte[0] : rawBody);
            return HexFormat.of().formatHex(mac.doFinal());
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to compute mock logistics callback signature");
        }
    }

    private String secret() {
        return properties.getMock() == null ? null : properties.getMock().getSecret();
    }
}
