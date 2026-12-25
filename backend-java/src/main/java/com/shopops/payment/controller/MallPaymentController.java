package com.shopops.payment.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.payment.dto.MockPaymentCallbackRequest;
import com.shopops.payment.dto.MockPaymentCallbackResponse;
import com.shopops.payment.dto.PaymentPayRequest;
import com.shopops.payment.dto.PaymentResponse;
import com.shopops.payment.service.MockPaymentCallbackService;
import com.shopops.payment.service.PaymentService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mall/orders")
public class MallPaymentController {
    private final PaymentService paymentService;
    private final MockPaymentCallbackService mockCallbackService;

    public MallPaymentController(PaymentService paymentService,
                                 MockPaymentCallbackService mockCallbackService) {
        this.paymentService = paymentService;
        this.mockCallbackService = mockCallbackService;
    }

    @PostMapping("/{id}/pay")
    public ApiResponse<PaymentResponse> pay(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String orderId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody PaymentPayRequest request) {
        return ApiResponse.ok(paymentService.pay(requireUser(principal), orderId,
                idempotencyKey, request));
    }

    @PostMapping("/{id}/pay/mock-callback")
    public ApiResponse<MockPaymentCallbackResponse> mockCallback(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String orderId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody MockPaymentCallbackRequest request) {
        return ApiResponse.ok(mockCallbackService.trigger(requireUser(principal), orderId,
                idempotencyKey, request));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
