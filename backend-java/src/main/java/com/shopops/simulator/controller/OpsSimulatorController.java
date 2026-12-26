package com.shopops.simulator.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.simulator.dto.OperationAcceptedResponse;
import com.shopops.simulator.dto.ResetBatchResponse;
import com.shopops.simulator.dto.SimulatorAgentResultRequest;
import com.shopops.simulator.dto.SimulatorInjectRequest;
import com.shopops.simulator.dto.SimulatorResetRequest;
import com.shopops.simulator.service.SimulatorInjectService;
import com.shopops.simulator.service.SimulatorResetService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ops/simulator")
public class OpsSimulatorController {
    private final SimulatorResetService resetService;
    private final SimulatorInjectService injectService;

    public OpsSimulatorController(SimulatorResetService resetService,
                                  SimulatorInjectService injectService) {
        this.resetService = resetService;
        this.injectService = injectService;
    }

    @PostMapping("/reset")
    public ResponseEntity<ApiResponse<ResetBatchResponse>> reset(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestBody SimulatorResetRequest request) {
        AuthenticatedUser user = requirePlatformAdmin(principal);
        return ResponseEntity.status(202).body(ApiResponse.ok(
                resetService.reset(user.userId(), request)));
    }

    @PostMapping("/reset/{batchId}/agent-result")
    public ApiResponse<ResetBatchResponse> agentResult(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("batchId") String batchId,
            @RequestHeader(value = "X-Service-Token", required = false) String serviceToken,
            @RequestBody SimulatorAgentResultRequest request) {
        AuthenticatedUser user = requirePlatformAdmin(principal);
        return ApiResponse.ok(resetService.agentResult(user.userId(), batchId, serviceToken,
                request));
    }

    @GetMapping("/reset-status")
    public ApiResponse<ResetBatchResponse> resetStatus(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestParam("batch_id") String batchId) {
        AuthenticatedUser user = requirePlatformAdmin(principal);
        return ApiResponse.ok(resetService.status(user.userId(), batchId));
    }

    @PostMapping("/inject")
    public ResponseEntity<ApiResponse<OperationAcceptedResponse>> inject(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestBody SimulatorInjectRequest request) {
        AuthenticatedUser user = requirePlatformAdmin(principal);
        return ResponseEntity.status(202).body(ApiResponse.ok(
                injectService.inject(user.userId(), request)));
    }

    private static AuthenticatedUser requirePlatformAdmin(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        if (!"PLATFORM_ADMIN".equals(principal.platformRole())) {
            throw new ApiException(ErrorCode.FORBIDDEN, "仅平台管理员可访问模拟器");
        }
        return principal;
    }
}
