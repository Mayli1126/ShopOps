package com.shopops.approval.controller;

import com.shopops.approval.dto.ApprovalCancelRequest;
import com.shopops.approval.dto.ApprovalCommentRequest;
import com.shopops.approval.dto.ApprovalDecisionResponse;
import com.shopops.approval.dto.ApprovalEventResponse;
import com.shopops.approval.dto.ApprovalReasonRequest;
import com.shopops.approval.dto.ApprovalResponse;
import com.shopops.approval.service.ApprovalService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.security.StoreContext;
import com.shopops.common.security.StoreContextHolder;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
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
@RequestMapping("/api/ops/approvals")
public class OpsApprovalController {
    private final ApprovalService approvalService;

    public OpsApprovalController(ApprovalService approvalService) {
        this.approvalService = approvalService;
    }

    @GetMapping
    public ApiResponse<PageResult<ApprovalResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "mode", required = false) String mode,
            @RequestParam(value = "biz_type", required = false) String bizType,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        StoreContext context = requireContext(principal);
        return ApiResponse.ok(approvalService.listApprovals(context.userId(), context.storeId(),
                status, mode, bizType, page, pageSize, sort));
    }

    @GetMapping("/{id}")
    public ApiResponse<ApprovalResponse> get(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String id) {
        StoreContext context = requireContext(principal);
        return ApiResponse.ok(approvalService.getApproval(context.userId(), context.storeId(), id));
    }

    @GetMapping("/{id}/events")
    public ApiResponse<PageResult<ApprovalEventResponse>> events(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String id,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize) {
        StoreContext context = requireContext(principal);
        return ApiResponse.ok(approvalService.listEvents(context.userId(), context.storeId(), id,
                page, pageSize));
    }

    @PostMapping("/{id}/approve")
    public ApiResponse<ApprovalDecisionResponse> approve(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String id,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody(required = false) ApprovalCommentRequest request) {
        StoreContext context = requireContext(principal);
        return ApiResponse.ok(approvalService.approve(context.userId(), context.storeId(), id,
                idempotencyKey, request == null ? null : request.comment()));
    }

    @PostMapping("/{id}/confirm")
    public ApiResponse<ApprovalDecisionResponse> confirm(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String id,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody(required = false) ApprovalCommentRequest request) {
        StoreContext context = requireContext(principal);
        return ApiResponse.ok(approvalService.confirm(context.userId(), context.storeId(), id,
                idempotencyKey, request == null ? null : request.comment()));
    }

    @PostMapping("/{id}/reject")
    public ApiResponse<ApprovalDecisionResponse> reject(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String id,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody ApprovalReasonRequest request) {
        StoreContext context = requireContext(principal);
        return ApiResponse.ok(approvalService.reject(context.userId(), context.storeId(), id,
                idempotencyKey, request == null ? null : request.reason()));
    }

    @PostMapping("/{id}/request-revision")
    public ApiResponse<ApprovalDecisionResponse> requestRevision(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String id,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody ApprovalReasonRequest request) {
        StoreContext context = requireContext(principal);
        return ApiResponse.ok(approvalService.requestRevision(context.userId(), context.storeId(), id,
                idempotencyKey, request == null ? null : request.reason()));
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<ApprovalDecisionResponse> cancel(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String id,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody(required = false) ApprovalCancelRequest request) {
        StoreContext context = requireContext(principal);
        return ApiResponse.ok(approvalService.cancel(context.userId(), context.storeId(), id,
                idempotencyKey, request == null ? null : request.reason()));
    }

    private static StoreContext requireContext(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        StoreContext context = StoreContextHolder.get();
        if (context == null) {
            throw new ApiException(ErrorCode.FORBIDDEN, "缺少店铺上下文");
        }
        return context;
    }
}
