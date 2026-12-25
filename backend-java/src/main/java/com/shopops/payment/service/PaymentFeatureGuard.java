package com.shopops.payment.service;

import com.shopops.common.config.AuthProperties;
import com.shopops.payment.config.PaymentProperties;
import com.shopops.payment.dto.MockPaymentInfo;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Runtime gate for dev/test-only mock payment callback triggers and Payment.mock_payment metadata.
 * Requires BOTH the explicit property and a non-production environment allowlist. Never exposes
 * secrets or signatures.
 */
@Component
public class PaymentFeatureGuard {
    private static final Set<String> MOCK_ENVIRONMENTS = Set.of("dev", "test", "demo");

    private final PaymentProperties paymentProperties;
    private final AuthProperties authProperties;

    public PaymentFeatureGuard(PaymentProperties paymentProperties, AuthProperties authProperties) {
        this.paymentProperties = paymentProperties;
        this.authProperties = authProperties;
    }

    public boolean isMockTriggerEnabled() {
        String env = authProperties.getEnvironment() == null ? "" : authProperties.getEnvironment().trim();
        boolean allowedEnv = MOCK_ENVIRONMENTS.contains(env.toLowerCase(Locale.ROOT));
        boolean mockAdapter = paymentProperties.getAdapter() != null
                && "mock".equalsIgnoreCase(paymentProperties.getAdapter().trim());
        return paymentProperties.isMockTriggerEnabled() && allowedEnv && mockAdapter;
    }

    public MockPaymentInfo mockInfoForChannel(String channel) {
        if (!isMockTriggerEnabled()) {
            return null;
        }
        if (channel == null || !"MOCK".equalsIgnoreCase(channel.trim())) {
            return null;
        }
        return new MockPaymentInfo(true, "mock", List.of("SUCCESS", "FAILED"));
    }
}
