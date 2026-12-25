package com.shopops.order.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.order.dto.CartAddRequest;
import com.shopops.order.dto.CartItemResponse;
import com.shopops.order.dto.CartResponse;
import com.shopops.order.dto.CartUpdateRequest;
import com.shopops.order.service.CartService;
import com.shopops.store.dto.OperationAcceptedResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mall/cart")
public class MallCartController {
    private final CartService cartService;

    public MallCartController(CartService cartService) {
        this.cartService = cartService;
    }

    @GetMapping
    public ApiResponse<CartResponse> getCart(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestParam("store_id") String storeId) {
        return ApiResponse.ok(cartService.getCart(requireUser(principal), storeId));
    }

    @PostMapping("/items")
    public ResponseEntity<ApiResponse<CartItemResponse>> addItem(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @Valid @RequestBody CartAddRequest request) {
        return ResponseEntity.status(201).body(ApiResponse.ok(
                cartService.addItem(requireUser(principal), request)));
    }

    @PatchMapping("/items/{itemId}")
    public ApiResponse<CartItemResponse> updateItem(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("itemId") String itemId,
            @RequestBody CartUpdateRequest request) {
        return ApiResponse.ok(cartService.updateItem(requireUser(principal), itemId, request));
    }

    @DeleteMapping("/items/{itemId}")
    public ApiResponse<OperationAcceptedResponse> deleteItem(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("itemId") String itemId) {
        return ApiResponse.ok(cartService.deleteItem(requireUser(principal), itemId));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
