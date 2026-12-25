package com.shopops.payment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * T09 payment adapter / mock trigger / stuck scan configuration.
 * The mock callback secret is only read from configuration and is never logged or returned.
 */
@Component
@ConfigurationProperties(prefix = "shopops.payment")
public class PaymentProperties {
    private String adapter = "mock";
    private boolean mockTriggerEnabled = true;
    private Mock mock = new Mock();
    private boolean stuckScanEnabled = true;
    private long stuckScanIntervalMs = 60000L;

    public String getAdapter() { return adapter; }
    public void setAdapter(String adapter) { this.adapter = adapter; }
    public boolean isMockTriggerEnabled() { return mockTriggerEnabled; }
    public void setMockTriggerEnabled(boolean mockTriggerEnabled) { this.mockTriggerEnabled = mockTriggerEnabled; }
    public Mock getMock() { return mock; }
    public void setMock(Mock mock) { this.mock = mock; }
    public boolean isStuckScanEnabled() { return stuckScanEnabled; }
    public void setStuckScanEnabled(boolean stuckScanEnabled) { this.stuckScanEnabled = stuckScanEnabled; }
    public long getStuckScanIntervalMs() { return stuckScanIntervalMs; }
    public void setStuckScanIntervalMs(long stuckScanIntervalMs) { this.stuckScanIntervalMs = stuckScanIntervalMs; }

    public static class Mock {
        private String secret = "mock-dev-callback-secret-change-me";

        public String getSecret() { return secret; }
        public void setSecret(String secret) { this.secret = secret; }
    }
}
