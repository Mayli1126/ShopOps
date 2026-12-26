package com.shopops.promotion.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
import com.shopops.promotion.dto.FlashSaleActivityResponse;
import com.shopops.promotion.dto.FlashSaleGrabRequest;
import com.shopops.promotion.dto.FlashSaleRecordResponse;
import com.shopops.promotion.service.FlashSaleGrabService;
import com.shopops.promotion.service.FlashSaleService;
import org.springframework.http.ResponseEntity;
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
@RequestMapping("/api/mall/flash-sales")
public class MallFlashSaleController {
    private final FlashSaleService flashSaleService;
    private final FlashSaleGrabService grabService;

    public MallFlashSaleController(FlashSaleService flashSaleService,
                                   FlashSaleGrabService grabService) {
        this.flashSaleService = flashSaleService;
        this.grabService = grabService;
    }

    @GetMapping
    public ApiResponse<PageResult<FlashSaleActivityResponse>> list(
            @RequestParam("store_id") String storeId,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(flashSaleService.listMall(storeId, page, pageSize, sort));
    }

    @GetMapping("/records/{recordId}")
    public ApiResponse<FlashSaleRecordResponse> record(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("recordId") String recordId) {
        return ApiResponse.ok(flashSaleService.getRecord(requireUser(principal), recordId));
    }

    @GetMapping("/{activityId}")
    public ApiResponse<FlashSaleActivityResponse> detail(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("activityId") String activityId) {
        return ApiResponse.ok(flashSaleService.getMall(requireUser(principal), activityId));
    }

    @PostMapping("/{activityId}/items/{itemId}/grab")
    public ResponseEntity<ApiResponse<FlashSaleRecordResponse>> grab(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("activityId") String activityId,
            @PathVariable("itemId") String itemId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody FlashSaleGrabRequest request) {
        return ResponseEntity.status(202).body(ApiResponse.ok(grabService.grab(
                requireUser(principal), activityId, itemId, idempotencyKey, request)));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
