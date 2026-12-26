package com.shopops.support.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.common.web.PageResult;
import com.shopops.support.dto.MallSupportMessageRequest;
import com.shopops.support.dto.SupportMessageResponse;
import com.shopops.support.dto.SupportTicketCreateRequest;
import com.shopops.support.dto.SupportTicketResponse;
import com.shopops.support.service.SupportTicketService;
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
@RequestMapping("/api/mall/support/tickets")
public class MallSupportController {
    private final SupportTicketService ticketService;

    public MallSupportController(SupportTicketService ticketService) {
        this.ticketService = ticketService;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<SupportTicketResponse>> create(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader(value = "X-Store-Id", required = false) String storeId,
            @RequestBody SupportTicketCreateRequest request) {
        return ResponseEntity.status(201).body(ApiResponse.ok(
                ticketService.create(requireUser(principal), storeId, request)));
    }

    @GetMapping
    public ApiResponse<PageResult<SupportTicketResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "page_size", required = false) Integer pageSize,
            @RequestParam(value = "sort", required = false) String sort) {
        return ApiResponse.ok(ticketService.listMine(requireUser(principal), page, pageSize, sort));
    }

    @GetMapping("/{id}")
    public ApiResponse<SupportTicketResponse> detail(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String ticketId) {
        return ApiResponse.ok(ticketService.getMine(requireUser(principal), ticketId));
    }

    @PostMapping("/{id}/messages")
    public ResponseEntity<ApiResponse<SupportMessageResponse>> appendMessage(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @PathVariable("id") String ticketId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody MallSupportMessageRequest request) {
        return ResponseEntity.status(201).body(ApiResponse.ok(ticketService.appendMessage(
                requireUser(principal), ticketId, idempotencyKey, request)));
    }

    private static String requireUser(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return principal.userId();
    }
}
