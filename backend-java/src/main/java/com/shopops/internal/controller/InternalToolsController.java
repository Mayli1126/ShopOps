package com.shopops.internal.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.JwtService;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.trace.TraceContext;
import com.shopops.common.web.ApiResponse;
import com.shopops.internal.dto.ToolInvokeRequest;
import com.shopops.internal.dto.ToolInvokeResult;
import com.shopops.internal.security.DelegationPrincipal;
import com.shopops.internal.service.InternalAuthSupport;
import com.shopops.internal.service.InternalToolService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** POST /api/internal/tools/invoke: service token + run delegation JWT + required headers. */
@RestController
@RequestMapping("/api/internal/tools")
public class InternalToolsController {
    private final InternalToolService toolService;
    private final InternalAuthSupport authSupport;

    public InternalToolsController(InternalToolService toolService,
                                   InternalAuthSupport authSupport) {
        this.toolService = toolService;
        this.authSupport = authSupport;
    }

    @PostMapping("/invoke")
    public ApiResponse<ToolInvokeResult> invoke(
            @AuthenticationPrincipal DelegationPrincipal principal,
            @RequestHeader(value = "X-Service-Token", required = false) String serviceToken,
            @RequestHeader(value = "X-Agent-Run-Id", required = false) String agentRunId,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId,
            @RequestBody(required = false) ToolInvokeRequest request) {
        authSupport.verifyServiceToken(serviceToken);
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        if (agentRunId == null || !OpsSupport.isUuid(agentRunId)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "X-Agent-Run-Id 必须为 UUID");
        }
        if (traceId == null || !TraceContext.VALID_ID.matcher(traceId).matches()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "X-Trace-Id 缺失或格式非法");
        }
        if (!principal.runId().equals(agentRunId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "委托令牌与运行标识不匹配");
        }
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        if (request.toolName() == null || request.toolName().isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "tool_name 不能为空");
        }
        JsonNode args = request.args();
        if (args == null || !args.isObject()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "args 必须为对象");
        }
        if (request.runId() == null || !OpsSupport.isUuid(request.runId())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "run_id 必须为 UUID");
        }
        if (!request.runId().equals(agentRunId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "请求 run_id 与委托令牌不匹配");
        }
        if (request.stepId() == null || request.stepId().isBlank()
                || request.callId() == null || request.callId().isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "step_id 与 call_id 不能为空");
        }
        DelegationPrincipal effective = new DelegationPrincipal(principal.userId(),
                principal.storeId(), principal.runId(), JwtService.DELEGATION_SCOPE,
                principal.jti(), principal.issuedAt(), principal.expiresAt());
        return ApiResponse.ok(toolService.invoke(effective, request));
    }
}
