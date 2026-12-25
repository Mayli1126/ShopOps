package com.shopops.logistics.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** T10 logistics adapter / mock trigger / scanner configuration. */
@Component
@ConfigurationProperties(prefix = "shopops.logistics")
public class LogisticsProperties {
    private String adapter = "mock";
    private boolean mockTriggerEnabled = true;
    private Mock mock = new Mock();
    private boolean autoCompleteScanEnabled = true;
    private long autoCompleteScanIntervalMs = 60000L;
    private int autoCompleteScanBatchSize = 100;
    private boolean stallScanEnabled = true;
    private long stallScanIntervalMs = 60000L;
    private int stallScanBatchSize = 100;

    public String getAdapter() { return adapter; }
    public void setAdapter(String adapter) { this.adapter = adapter; }
    public boolean isMockTriggerEnabled() { return mockTriggerEnabled; }
    public void setMockTriggerEnabled(boolean mockTriggerEnabled) { this.mockTriggerEnabled = mockTriggerEnabled; }
    public Mock getMock() { return mock; }
    public void setMock(Mock mock) { this.mock = mock; }
    public boolean isAutoCompleteScanEnabled() { return autoCompleteScanEnabled; }
    public void setAutoCompleteScanEnabled(boolean autoCompleteScanEnabled) { this.autoCompleteScanEnabled = autoCompleteScanEnabled; }
    public long getAutoCompleteScanIntervalMs() { return autoCompleteScanIntervalMs; }
    public void setAutoCompleteScanIntervalMs(long autoCompleteScanIntervalMs) { this.autoCompleteScanIntervalMs = autoCompleteScanIntervalMs; }
    public int getAutoCompleteScanBatchSize() { return autoCompleteScanBatchSize; }
    public void setAutoCompleteScanBatchSize(int autoCompleteScanBatchSize) { this.autoCompleteScanBatchSize = autoCompleteScanBatchSize; }
    public boolean isStallScanEnabled() { return stallScanEnabled; }
    public void setStallScanEnabled(boolean stallScanEnabled) { this.stallScanEnabled = stallScanEnabled; }
    public long getStallScanIntervalMs() { return stallScanIntervalMs; }
    public void setStallScanIntervalMs(long stallScanIntervalMs) { this.stallScanIntervalMs = stallScanIntervalMs; }
    public int getStallScanBatchSize() { return stallScanBatchSize; }
    public void setStallScanBatchSize(int stallScanBatchSize) { this.stallScanBatchSize = stallScanBatchSize; }

    public static class Mock {
        private String secret = "mock-dev-logistics-secret-change-me";

        public String getSecret() { return secret; }
        public void setSecret(String secret) { this.secret = secret; }
    }
}
