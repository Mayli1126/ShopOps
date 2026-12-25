package com.shopops.payment.adapter;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Maps provider ids (callback path / Pay channel) to registered PaymentAdapter beans. */
@Service
public class PaymentAdapterRegistry {
    private final Map<String, PaymentAdapter> adapters;

    public PaymentAdapterRegistry(List<PaymentAdapter> adapterBeans) {
        Map<String, PaymentAdapter> map = new LinkedHashMap<>();
        for (PaymentAdapter adapter : adapterBeans) {
            String provider = adapter.provider();
            if (provider == null || provider.isBlank()) {
                throw new IllegalStateException("PaymentAdapter provider must not be blank");
            }
            if (map.put(provider, adapter) != null) {
                throw new IllegalStateException("Duplicate PaymentAdapter provider: " + provider);
            }
        }
        this.adapters = Collections.unmodifiableMap(map);
    }

    public Optional<PaymentAdapter> find(String provider) {
        return Optional.ofNullable(provider == null ? null : adapters.get(provider));
    }

    public PaymentAdapter require(String provider) {
        return find(provider).orElseThrow(() -> new ApiException(ErrorCode.VALIDATION_ERROR,
                "未知支付 provider", Map.of("field", "provider")));
    }
}
