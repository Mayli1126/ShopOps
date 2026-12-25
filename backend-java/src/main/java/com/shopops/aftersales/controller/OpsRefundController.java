package com.shopops.aftersales.controller;

import com.shopops.aftersales.dto.InspectionRequest;
import com.shopops.aftersales.dto.ManualCloseRequest;
import com.shopops.aftersales.dto.RefundResponse;
import com.shopops.aftersales.dto.ReturnOrderResponse;
import com.shopops.aftersales.service.RefundManagementService;
import com.shopops.aftersales.service.RefundQueryService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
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
@RequestMapping("/api/ops/refunds")
public class OpsRefundController {
    private final RefundQueryService queryService;
    private final RefundManagementService managementService;

    public OpsRefundController(RefundQueryService queryService,
                               RefundManagementService managementService) {
        this.queryService = queryService;
        this.managementService = managementService;
    }

    @GetMapping
    public ApiResponse<PageResult<RefundResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "refund_type", required = false) String refundType,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(queryService.listOps(requireUser(principal), storeId, from, to, status,
                refundType, page, pageSize, sort));
    }

    @GetMapping("/{id}")
    public ApiResponse<RefundResponse> get(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String refundId) {
        return ApiResponse.ok(queryService.getOps(requireUser(principal), storeId, refundId));
    }

    @PostMapping("/{id}/return-received")
    public ApiResponse<ReturnOrderResponse> returnReceived(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String refundId,
            @RequestHeader("Idempotency-Key") String idempotencyKey) {
        return ApiResponse.ok(managementService.opsReturnReceived(requireUser(principal), storeId,
                refundId, idempotencyKey).data());
    }

    @PostMapping("/{id}/inspection")
    public ApiResponse<RefundResponse> inspection(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String refundId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody InspectionRequest request) {
        return ApiResponse.ok(managementService.opsInspection(requireUser(principal), storeId,
                refundId, idempotencyKey, request).data());
    }

    @PostMapping("/{id}/manual-close")
    public ApiResponse<RefundResponse> manualClose(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String refundId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody ManualCloseRequest request) {
        return ApiResponse.ok(managementService.opsManualClose(requireUser(principal), storeId,
                refundId, idempotencyKey, request).data());
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
