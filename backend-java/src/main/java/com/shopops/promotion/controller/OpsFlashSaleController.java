package com.shopops.promotion.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
import com.shopops.promotion.dto.FlashSaleActivityResponse;
import com.shopops.promotion.dto.FlashSaleCreateRequest;
import com.shopops.promotion.dto.FlashSaleUpdateRequest;
import com.shopops.promotion.service.FlashSaleService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ops/flash-sales")
public class OpsFlashSaleController {
    private final FlashSaleService service;

    public OpsFlashSaleController(FlashSaleService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<PageResult<FlashSaleActivityResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(service.listOps(requireUser(principal), storeId, status, page,
                pageSize, sort));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<FlashSaleActivityResponse>> create(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestBody FlashSaleCreateRequest request) {
        return ResponseEntity.status(201).body(ApiResponse.ok(service.create(
                requireUser(principal), storeId, request)));
    }

    @GetMapping("/{id}")
    public ApiResponse<FlashSaleActivityResponse> detail(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String id) {
        return ApiResponse.ok(service.getOps(requireUser(principal), storeId, id));
    }

    @PutMapping("/{id}")
    public ApiResponse<FlashSaleActivityResponse> update(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String id,
            @RequestBody FlashSaleUpdateRequest request) {
        return ApiResponse.ok(service.update(requireUser(principal), storeId, id, request));
    }

    @PostMapping("/{id}/pause")
    public ApiResponse<FlashSaleActivityResponse> pause(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @PathVariable("id") String id) {
        return ApiResponse.ok(service.manualTransition(requireUser(principal), storeId, id,
                "pause", idempotencyKey));
    }

    @PostMapping("/{id}/resume")
    public ApiResponse<FlashSaleActivityResponse> resume(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @PathVariable("id") String id) {
        return ApiResponse.ok(service.manualTransition(requireUser(principal), storeId, id,
                "resume", idempotencyKey));
    }

    @PostMapping("/{id}/end")
    public ApiResponse<FlashSaleActivityResponse> end(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @PathVariable("id") String id) {
        return ApiResponse.ok(service.manualTransition(requireUser(principal), storeId, id,
                "end", idempotencyKey));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
