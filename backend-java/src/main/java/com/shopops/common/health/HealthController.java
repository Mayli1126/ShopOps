package com.shopops.common.health;

import com.shopops.common.web.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public health endpoint from §8.4.9. It reports infrastructure liveness only and does not imply
 * any business acceptance is complete.
 */
@RestController
@Tag(name = "ops-config")
public class HealthController {

    @GetMapping("/api/ops/health")
    @Operation(summary = "运营健康检查（公开）", operationId = "getOpsHealth")
    public ApiResponse<HealthData> health() {
        return ApiResponse.ok(new HealthData("UP", "backend-java", "2.1"));
    }
}
