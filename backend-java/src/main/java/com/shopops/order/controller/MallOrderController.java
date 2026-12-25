package com.shopops.order.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
import com.shopops.order.dto.CheckoutRequest;
import com.shopops.order.dto.OrderAddressUpdateRequest;
import com.shopops.order.dto.OrderCancelRequest;
import com.shopops.order.dto.OrderResponse;
import com.shopops.order.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mall/orders")
public class MallOrderController {
    private final OrderService orderService;

    public MallOrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<OrderResponse>> create(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody CheckoutRequest request) {
        OrderService.OrderResult result = orderService.createOrder(
                requireUser(principal), idempotencyKey, request);
        return ResponseEntity.status(result.httpStatus()).body(ApiResponse.ok(result.order()));
    }

    @GetMapping
    public ApiResponse<PageResult<OrderResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(orderService.listOrders(
                requireUser(principal), from, to, status, page, pageSize, sort));
    }

    @GetMapping("/{id}")
    public ApiResponse<OrderResponse> get(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String id) {
        return ApiResponse.ok(orderService.getOrder(requireUser(principal), id));
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<ApiResponse<OrderResponse>> cancel(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String id,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody(required = false) OrderCancelRequest request) {
        OrderService.OrderResult result = orderService.cancelOrder(
                requireUser(principal), id, idempotencyKey, request);
        return ResponseEntity.status(result.httpStatus()).body(ApiResponse.ok(result.order()));
    }

    @PatchMapping("/{id}/address")
    public ApiResponse<OrderResponse> updateAddress(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String id,
            @Valid @RequestBody OrderAddressUpdateRequest request) {
        return ApiResponse.ok(orderService.updateOrderAddress(
                requireUser(principal), id, request.addressId()));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
