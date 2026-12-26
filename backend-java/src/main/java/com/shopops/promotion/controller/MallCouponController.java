package com.shopops.promotion.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
import com.shopops.promotion.dto.CouponResponse;
import com.shopops.promotion.dto.UserCouponResponse;
import com.shopops.promotion.service.CouponService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MallCouponController {
    private final CouponService service;

    public MallCouponController(CouponService service) {
        this.service = service;
    }

    @GetMapping("/api/mall/coupons")
    public ApiResponse<PageResult<CouponResponse>> list(
            @RequestParam("store_id") String storeId,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(service.listMall(storeId, page, pageSize, sort));
    }

    @PostMapping("/api/mall/coupons/{couponId}/claim")
    public ApiResponse<UserCouponResponse> claim(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("couponId") String couponId,
            @RequestHeader("Idempotency-Key") String idempotencyKey) {
        return ApiResponse.ok(service.claim(requireUser(principal), couponId, idempotencyKey));
    }

    @GetMapping("/api/mall/my-coupons")
    public ApiResponse<PageResult<UserCouponResponse>> mine(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(service.listMyCoupons(requireUser(principal), page, pageSize, sort));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
