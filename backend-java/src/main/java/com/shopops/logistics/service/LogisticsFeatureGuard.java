package com.shopops.logistics.service;

import com.shopops.common.config.AuthProperties;
import com.shopops.logistics.config.LogisticsProperties;
import com.shopops.logistics.dto.MockLogisticsInfo;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Runtime gate for dev/test-only mock logistics event trigger + mock_logistics metadata. */
@Component
public class LogisticsFeatureGuard {
    private static final Set<String> MOCK_ENVIRONMENTS = Set.of("dev", "test", "demo");
    private static final List<String> EVENT_CODES = List.of(
            "PICKED_UP", "IN_TRANSIT", "OUT_FOR_DELIVERY", "DELIVERED", "EXCEPTION");

    private final LogisticsProperties properties;
    private final AuthProperties authProperties;

    public LogisticsFeatureGuard(LogisticsProperties properties, AuthProperties authProperties) {
        this.properties = properties;
        this.authProperties = authProperties;
    }

    public boolean isMockTriggerEnabled() {
        String env = authProperties.getEnvironment() == null ? "" : authProperties.getEnvironment().trim();
        boolean allowedEnv = MOCK_ENVIRONMENTS.contains(env.toLowerCase(Locale.ROOT));
        boolean mockAdapter = properties.getAdapter() != null
                && "mock".equalsIgnoreCase(properties.getAdapter().trim());
        return properties.isMockTriggerEnabled() && allowedEnv && mockAdapter;
    }

    public MockLogisticsInfo mockInfo() {
        if (!isMockTriggerEnabled()) {
            return null;
        }
        return new MockLogisticsInfo(true, "mock", EVENT_CODES);
    }
}
