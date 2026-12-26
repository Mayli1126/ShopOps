package com.shopops.ad.controller;

import com.shopops.ad.dto.AdFindingResponse;
import com.shopops.ad.dto.AdImportBatchResponse;
import com.shopops.ad.dto.AdImportRejectRequest;
import com.shopops.ad.service.AdFindingService;
import com.shopops.ad.service.AdImportService;
import com.shopops.ad.service.AdMetricsService;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

@RestController
@RequestMapping("/api/ops/ads")
public class OpsAdController {
    private final AdMetricsService metricsService;
    private final AdFindingService findingService;
    private final AdImportService importService;

    public OpsAdController(AdMetricsService metricsService, AdFindingService findingService,
                           AdImportService importService) {
        this.metricsService = metricsService;
        this.findingService = findingService;
        this.importService = importService;
    }

    @GetMapping("/performance")
    public ApiResponse<Map<String, Object>> performance(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "campaign_id", required = false) String campaignId,
            @RequestParam(value = "product_id", required = false) String productId,
            @RequestParam(value = "metrics", required = false) String metrics) {
        return ApiResponse.ok(metricsService.performance(requireUser(principal), storeId, from,
                to, campaignId, productId, metrics));
    }

    @GetMapping("/anomalies")
    public ApiResponse<PageResult<AdFindingResponse>> anomalies(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "campaign_id", required = false) String campaignId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "anomaly_type", required = false) String anomalyType,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(findingService.listFindings(requireUser(principal), storeId,
                campaignId, status, anomalyType, page, pageSize, sort));
    }

    @PostMapping("/imports")
    public ResponseEntity<ApiResponse<AdImportBatchResponse>> upload(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "import_mode", required = false) String importMode) {
        return ResponseEntity.status(201).body(ApiResponse.ok(importService.upload(
                requireUser(principal), storeId, idempotencyKey, file, importMode)));
    }

    @GetMapping("/imports")
    public ApiResponse<PageResult<AdImportBatchResponse>> listImports(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(importService.list(requireUser(principal), storeId, status, page,
                pageSize, sort));
    }

    @GetMapping("/imports/{batchId}")
    public ApiResponse<AdImportBatchResponse> getImport(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("batchId") String batchId) {
        return ApiResponse.ok(importService.get(requireUser(principal), storeId, batchId));
    }

    @PostMapping("/imports/{batchId}/apply")
    public ApiResponse<AdImportBatchResponse> applyImport(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @PathVariable("batchId") String batchId) {
        return ApiResponse.ok(importService.applyManual(requireUser(principal), storeId, batchId,
                idempotencyKey));
    }

    @PostMapping("/imports/{batchId}/reject")
    public ApiResponse<AdImportBatchResponse> rejectImport(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("batchId") String batchId,
            @RequestBody AdImportRejectRequest request) {
        return ApiResponse.ok(importService.reject(requireUser(principal), storeId, batchId,
                request));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
