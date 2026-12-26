package com.shopops.ad.controller;

import com.shopops.ad.dto.AdCampaignCreateRequest;
import com.shopops.ad.dto.AdCampaignResponse;
import com.shopops.ad.dto.AdTargetUpdateRequest;
import com.shopops.ad.service.AdCampaignService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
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

import java.util.Map;

@RestController
@RequestMapping("/api/ops/ad-campaigns")
public class OpsAdCampaignController {
    private final AdCampaignService campaignService;

    public OpsAdCampaignController(AdCampaignService campaignService) {
        this.campaignService = campaignService;
    }

    @GetMapping
    public ApiResponse<PageResult<AdCampaignResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "product_id", required = false) String productId,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(campaignService.list(requireUser(principal), storeId, status,
                productId, page, pageSize, sort));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<AdCampaignResponse>> create(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestBody AdCampaignCreateRequest request) {
        return ResponseEntity.status(201).body(ApiResponse.ok(
                campaignService.create(requireUser(principal), storeId, request)));
    }

    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> detail(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String campaignId) {
        return ApiResponse.ok(campaignService.detail(requireUser(principal), storeId, campaignId));
    }

    @PostMapping("/{id}/resume")
    public ApiResponse<AdCampaignResponse> resume(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String campaignId) {
        return ApiResponse.ok(campaignService.manualResume(requireUser(principal), storeId,
                campaignId));
    }

    @GetMapping("/{id}/target")
    public ApiResponse<Map<String, Object>> getTarget(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String campaignId) {
        return ApiResponse.ok(campaignService.target(requireUser(principal), storeId, campaignId));
    }

    @PutMapping("/{id}/target")
    public ApiResponse<Map<String, Object>> updateTarget(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String campaignId,
            @RequestBody AdTargetUpdateRequest request) {
        return ApiResponse.ok(campaignService.updateTarget(requireUser(principal), storeId,
                campaignId, request));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
