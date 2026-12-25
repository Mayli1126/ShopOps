package com.shopops.support;

import com.shopops.common.security.StoreContext;
import com.shopops.common.security.StoreContextHolder;
import com.shopops.common.web.ApiResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Test-only /api/ops/** probe used to exercise the real SecurityFilterChain and
 * StoreAccessInterceptor; not part of production sources.
 */
@RestController
@Profile("test")
public class OpsProbeController {

    @GetMapping("/api/ops/__probe")
    public ApiResponse<Map<String, Object>> probe() {
        StoreContext context = StoreContextHolder.get();
        Map<String, Object> data = new LinkedHashMap<>();
        if (context != null) {
            data.put("user_id", context.userId());
            data.put("store_id", context.storeId());
            data.put("role", context.role());
        }
        return ApiResponse.ok(data);
    }
}
