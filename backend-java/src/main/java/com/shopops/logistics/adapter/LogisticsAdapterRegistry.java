package com.shopops.logistics.adapter;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class LogisticsAdapterRegistry {
    private final Map<String, LogisticsAdapter> adapters;

    public LogisticsAdapterRegistry(List<LogisticsAdapter> adapterBeans) {
        Map<String, LogisticsAdapter> map = new LinkedHashMap<>();
        for (LogisticsAdapter adapter : adapterBeans) {
            String provider = adapter.provider();
            if (provider == null || provider.isBlank()) {
                throw new IllegalStateException("LogisticsAdapter provider must not be blank");
            }
            if (map.put(provider, adapter) != null) {
                throw new IllegalStateException("Duplicate LogisticsAdapter provider: " + provider);
            }
        }
        this.adapters = Collections.unmodifiableMap(map);
    }

    public Optional<LogisticsAdapter> find(String provider) {
        return Optional.ofNullable(provider == null ? null : adapters.get(provider));
    }

    public LogisticsAdapter require(String provider) {
        return find(provider).orElseThrow(() -> new ApiException(ErrorCode.VALIDATION_ERROR,
                "未知物流 provider", Map.of("field", "provider")));
    }
}
