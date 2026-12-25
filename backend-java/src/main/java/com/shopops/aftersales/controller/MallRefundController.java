package com.shopops.aftersales.controller;

import com.shopops.aftersales.dto.RefundCreateRequest;
import com.shopops.aftersales.dto.RefundResponse;
import com.shopops.aftersales.dto.ReturnOrderResponse;
import com.shopops.aftersales.dto.ReturnShipmentRequest;
import com.shopops.aftersales.service.RefundManagementService;
import com.shopops.aftersales.service.RefundProposalService;
import com.shopops.aftersales.service.RefundQueryService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mall")
public class MallRefundController {
    private final RefundProposalService proposalService;
    private final RefundQueryService queryService;
    private final RefundManagementService managementService;

    public MallRefundController(RefundProposalService proposalService,
                                RefundQueryService queryService,
                                RefundManagementService managementService) {
        this.proposalService = proposalService;
        this.queryService = queryService;
        this.managementService = managementService;
    }

    @PostMapping("/orders/{id}/refund-requests")
    public ResponseEntity<ApiResponse<RefundResponse>> createRefundRequest(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String orderId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody RefundCreateRequest request) {
        RefundProposalService.Result result = proposalService.createConsumerRequest(
                requireUser(principal), orderId, idempotencyKey, request);
        return ResponseEntity.status(result.httpStatus()).body(ApiResponse.ok(result.refund()));
    }

    @GetMapping("/refunds/{refundId}")
    public ApiResponse<RefundResponse> getRefund(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("refundId") String refundId) {
        return ApiResponse.ok(queryService.getOwner(requireUser(principal), refundId));
    }

    @PostMapping("/refunds/{refundId}/cancel")
    public ApiResponse<RefundResponse> cancel(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("refundId") String refundId,
            @RequestHeader("Idempotency-Key") String idempotencyKey) {
        return ApiResponse.ok(managementService.cancel(requireUser(principal), refundId,
                idempotencyKey).data());
    }

    @PostMapping("/refunds/{refundId}/return-shipment")
    public ApiResponse<ReturnOrderResponse> returnShipment(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("refundId") String refundId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody ReturnShipmentRequest request) {
        return ApiResponse.ok(managementService.returnShipment(requireUser(principal), refundId,
                idempotencyKey, request).data());
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
