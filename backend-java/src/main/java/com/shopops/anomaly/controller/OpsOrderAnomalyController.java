package com.shopops.anomaly.controller;

import com.shopops.anomaly.dto.AnomalyActionRequest;
import com.shopops.anomaly.dto.AnomalyActionResponse;
import com.shopops.anomaly.dto.AnomalyPlanRequest;
import com.shopops.anomaly.dto.AnomalyReasonRequest;
import com.shopops.anomaly.dto.AnomalyScanRequest;
import com.shopops.anomaly.dto.AnomalyTicketResponse;
import com.shopops.anomaly.service.AnomalyScanService;
import com.shopops.anomaly.service.AnomalyService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
import com.shopops.store.dto.OperationAcceptedResponse;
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
@RequestMapping("/api/ops/order-anomalies")
public class OpsOrderAnomalyController {
    private final AnomalyScanService scanService;
    private final AnomalyService anomalyService;

    public OpsOrderAnomalyController(AnomalyScanService scanService,
                                     AnomalyService anomalyService) {
        this.scanService = scanService;
        this.anomalyService = anomalyService;
    }

    @PostMapping("/scan")
    public ResponseEntity<ApiResponse<OperationAcceptedResponse>> scan(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestBody(required = false) AnomalyScanRequest request) {
        String scope = request == null ? null : request.scope();
        OperationAcceptedResponse accepted = scanService.scan(requireUser(principal), storeId,
                scope);
        return ResponseEntity.status(202).body(ApiResponse.ok(accepted));
    }

    @GetMapping
    public ApiResponse<PageResult<AnomalyTicketResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "anomaly_type", required = false) String anomalyType,
            @RequestParam(value = "risk_level", required = false) String riskLevel,
            @RequestParam(value = "priority", required = false) String priority,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(anomalyService.list(requireUser(principal), storeId, from, to,
                status, anomalyType, riskLevel, priority, page, pageSize, sort));
    }

    @GetMapping("/{id}")
    public ApiResponse<AnomalyTicketResponse> detail(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String ticketId) {
        return ApiResponse.ok(anomalyService.detail(requireUser(principal), storeId, ticketId));
    }

    @PostMapping("/{id}/ack")
    public ApiResponse<AnomalyTicketResponse> ack(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String ticketId) {
        return ApiResponse.ok(anomalyService.ack(requireUser(principal), storeId, ticketId));
    }

    @PostMapping("/{id}/manual-takeover")
    public ApiResponse<AnomalyTicketResponse> manualTakeover(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String ticketId,
            @RequestBody AnomalyReasonRequest request) {
        return ApiResponse.ok(anomalyService.manualTakeover(requireUser(principal), storeId,
                ticketId, request));
    }

    @PostMapping("/{id}/close")
    public ApiResponse<AnomalyTicketResponse> close(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String ticketId,
            @RequestBody AnomalyReasonRequest request) {
        return ApiResponse.ok(anomalyService.close(requireUser(principal), storeId, ticketId,
                request));
    }

    @PostMapping("/{id}/actions")
    public ApiResponse<AnomalyActionResponse> executeAction(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String ticketId,
            @RequestBody AnomalyActionRequest request) {
        return ApiResponse.ok(anomalyService.executeAction(requireUser(principal), storeId,
                ticketId, request));
    }

    @PostMapping("/{id}/plan")
    public ApiResponse<AnomalyTicketResponse> savePlan(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String ticketId,
            @RequestBody AnomalyPlanRequest request) {
        return ApiResponse.ok(anomalyService.savePlan(requireUser(principal), storeId, ticketId,
                request));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
