package com.shopops.logistics.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.logistics.dto.LogisticsResponse;
import com.shopops.logistics.dto.ReviewRequest;
import com.shopops.logistics.dto.ReviewResponse;
import com.shopops.logistics.service.LogisticsQueryService;
import com.shopops.logistics.service.OrderCompletionService;
import com.shopops.logistics.service.ReviewService;
import com.shopops.order.dto.OrderResponse;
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
@RequestMapping("/api/mall/orders")
public class MallLogisticsController {
    private final LogisticsQueryService logisticsQueryService;
    private final OrderCompletionService orderCompletionService;
    private final ReviewService reviewService;

    public MallLogisticsController(LogisticsQueryService logisticsQueryService,
                                   OrderCompletionService orderCompletionService,
                                   ReviewService reviewService) {
        this.logisticsQueryService = logisticsQueryService;
        this.orderCompletionService = orderCompletionService;
        this.reviewService = reviewService;
    }

    @GetMapping("/{id}/logistics")
    public ApiResponse<LogisticsResponse> logistics(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String orderId) {
        return ApiResponse.ok(logisticsQueryService.getForOwner(requireUser(principal), orderId));
    }

    @PostMapping("/{id}/confirm-receipt")
    public ApiResponse<OrderResponse> confirmReceipt(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String orderId,
            @RequestHeader("Idempotency-Key") String idempotencyKey) {
        return ApiResponse.ok(orderCompletionService.confirmReceipt(
                requireUser(principal), orderId, idempotencyKey).order());
    }

    @PostMapping("/{id}/reviews")
    public ResponseEntity<ApiResponse<ReviewResponse>> createReview(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String orderId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody ReviewRequest request) {
        ReviewService.Result result = reviewService.createReview(
                requireUser(principal), orderId, idempotencyKey, request);
        return ResponseEntity.status(result.httpStatus()).body(ApiResponse.ok(result.review()));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
