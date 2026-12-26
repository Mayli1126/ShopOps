package com.shopops.support.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
import com.shopops.support.dto.OpsSupportMessageRequest;
import com.shopops.support.dto.SupportAssignRequest;
import com.shopops.support.dto.SupportMessageResponse;
import com.shopops.support.dto.SupportReasonRequest;
import com.shopops.support.dto.SupportTicketResponse;
import com.shopops.support.service.OpsSupportTicketService;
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
@RequestMapping("/api/ops/support/tickets")
public class OpsSupportController {
    private final OpsSupportTicketService ticketService;

    public OpsSupportController(OpsSupportTicketService ticketService) {
        this.ticketService = ticketService;
    }

    @GetMapping
    public ApiResponse<PageResult<SupportTicketResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "priority", required = false) String priority,
            @RequestParam(value = "intent", required = false) String intent,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(ticketService.list(requireUser(principal), storeId, status, priority,
                intent, page, pageSize, sort));
    }

    @GetMapping("/{id}")
    public ApiResponse<SupportTicketResponse> detail(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String ticketId) {
        return ApiResponse.ok(ticketService.detail(requireUser(principal), storeId, ticketId));
    }

    @PostMapping("/{id}/messages")
    public ResponseEntity<ApiResponse<SupportMessageResponse>> sendMessage(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String ticketId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody OpsSupportMessageRequest request) {
        return ResponseEntity.status(201).body(ApiResponse.ok(ticketService.sendMessage(
                requireUser(principal), storeId, ticketId, idempotencyKey, request)));
    }

    @PostMapping("/{id}/assign")
    public ApiResponse<SupportTicketResponse> assign(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String ticketId,
            @RequestBody SupportAssignRequest request) {
        return ApiResponse.ok(ticketService.assign(requireUser(principal), storeId, ticketId,
                request));
    }

    @PostMapping("/{id}/transfer")
    public ApiResponse<SupportTicketResponse> transfer(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String ticketId,
            @RequestBody SupportReasonRequest request) {
        return ApiResponse.ok(ticketService.transfer(requireUser(principal), storeId, ticketId,
                request));
    }

    @PostMapping("/{id}/resolve")
    public ApiResponse<SupportTicketResponse> resolve(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String ticketId,
            @RequestBody(required = false) SupportReasonRequest request) {
        return ApiResponse.ok(ticketService.resolve(requireUser(principal), storeId, ticketId,
                request));
    }

    @PostMapping("/{id}/close")
    public ApiResponse<SupportTicketResponse> close(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("X-Store-Id") String storeId,
            @PathVariable("id") String ticketId,
            @RequestBody SupportReasonRequest request) {
        return ApiResponse.ok(ticketService.close(requireUser(principal), storeId, ticketId,
                request));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
