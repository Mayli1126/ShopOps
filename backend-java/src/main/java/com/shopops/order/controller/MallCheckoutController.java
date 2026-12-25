package com.shopops.order.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.order.dto.CheckoutPreviewResponse;
import com.shopops.order.dto.CheckoutRequest;
import com.shopops.order.service.CheckoutService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mall/checkout")
public class MallCheckoutController {
    private final CheckoutService checkoutService;

    public MallCheckoutController(CheckoutService checkoutService) {
        this.checkoutService = checkoutService;
    }

    @PostMapping("/preview")
    public ApiResponse<CheckoutPreviewResponse> preview(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestBody CheckoutRequest request) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return ApiResponse.ok(checkoutService.preview(principal.userId(), request));
    }
}
