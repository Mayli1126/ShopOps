package com.shopops.internal.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.approval.dto.ApprovalDecisionResponse;
import com.shopops.approval.repository.ApprovalRepository;
import com.shopops.approval.repository.ApprovalRows.ApprovalRow;
import com.shopops.approval.service.ApprovalService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.trace.TraceContext;
import com.shopops.common.web.ApiResponse;
import com.shopops.internal.security.DelegationPrincipal;
import com.shopops.internal.service.InternalAuthSupport;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Iterator;
import java.util.Map;

/**
 * POST /api/internal/approvals/{approvalId}/cancel: Agent run cancellation path that reuses
 * ApprovalService.cancel (requester-only, store-scoped, idempotent; never rolls back executed work).
 */
@RestController
@RequestMapping("/api/internal/approvals")
public class InternalApprovalCancelController {
    private final ApprovalService approvalService;
    private final ApprovalRepository approvalRepository;
    private final InternalAuthSupport authSupport;

    public InternalApprovalCancelController(ApprovalService approvalService,
                                            ApprovalRepository approvalRepository,
                                            InternalAuthSupport authSupport) {
        this.approvalService = approvalService;
        this.approvalRepository = approvalRepository;
        this.authSupport = authSupport;
    }

    @PostMapping("/{approvalId}/cancel")
    public ApiResponse<ApprovalDecisionResponse> cancel(
            @AuthenticationPrincipal DelegationPrincipal principal,
            @PathVariable("approvalId") String approvalId,
            @RequestHeader(value = "X-Service-Token", required = false) String serviceToken,
            @RequestHeader(value = "X-Agent-Run-Id", required = false) String agentRunId,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) JsonNode body) {
        authSupport.verifyServiceToken(serviceToken);
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        if (!OpsSupport.isUuid(approvalId)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "approvalId 必须为 UUID",
                    Map.of("field", "approvalId"));
        }
        if (agentRunId == null || !OpsSupport.isUuid(agentRunId)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "X-Agent-Run-Id 必须为 UUID",
                    Map.of("field", "X-Agent-Run-Id"));
        }
        if (traceId == null || !TraceContext.VALID_ID.matcher(traceId).matches()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "X-Trace-Id 缺失或格式非法",
                    Map.of("field", "X-Trace-Id"));
        }
        if (!principal.runId().equals(agentRunId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "委托令牌与运行标识不匹配");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 不能为空",
                    Map.of("field", "Idempotency-Key"));
        }
        String reason = parseReason(body);
        ApprovalRow approval = approvalRepository.findById(approvalId).orElse(null);
        if (approval != null && principal.storeId().equals(approval.storeId())
                && approval.agentRunId() != null && !approval.agentRunId().isBlank()
                && !principal.runId().equals(approval.agentRunId())) {
            throw new ApiException(ErrorCode.FORBIDDEN, "审批与运行标识不匹配");
        }
        return ApiResponse.ok(approvalService.cancel(principal.userId(), principal.storeId(),
                approvalId, idempotencyKey, reason));
    }

    private String parseReason(JsonNode body) {
        if (body == null || body.isNull()) {
            return null;
        }
        if (!body.isObject()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体必须为 JSON 对象",
                    Map.of("field", "body"));
        }
        Iterator<String> fields = body.fieldNames();
        while (fields.hasNext()) {
            String name = fields.next();
            if (!"reason".equals(name)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "不允许的字段",
                        Map.of("field", name));
            }
        }
        JsonNode reason = body.get("reason");
        if (reason == null || reason.isNull()) {
            return null;
        }
        if (!reason.isTextual()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "reason 必须为字符串",
                    Map.of("field", "reason"));
        }
        String text = reason.asText();
        if (text.length() > 512) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "reason 长度不能超过 512",
                    Map.of("field", "reason"));
        }
        return text;
    }
}
