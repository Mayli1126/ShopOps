package com.shopops.approval.controller;

import com.shopops.approval.dto.ActionCatalogResponse;
import com.shopops.approval.dto.ActionProposalRequest;
import com.shopops.approval.dto.ActionProposalResponse;
import com.shopops.approval.service.ActionCatalogService;
import com.shopops.approval.service.ActionProposalService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.security.StoreContext;
import com.shopops.common.security.StoreContextHolder;
import com.shopops.common.web.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ops/actions")
public class OpsActionController {
    private final ActionCatalogService catalogService;
    private final ActionProposalService proposalService;

    public OpsActionController(ActionCatalogService catalogService,
                               ActionProposalService proposalService) {
        this.catalogService = catalogService;
        this.proposalService = proposalService;
    }

    @GetMapping("/catalog")
    public ApiResponse<ActionCatalogResponse> catalog(
            @AuthenticationPrincipal AuthenticatedUser principal) {
        StoreContext context = requireContext(principal);
        return ApiResponse.ok(catalogService.catalog(context.userId(), context.storeId()));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<ActionProposalResponse>> propose(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody ActionProposalRequest request) {
        StoreContext context = requireContext(principal);
        ActionProposalService.ProposalResult result = proposalService.propose(
                context.userId(), context.storeId(), idempotencyKey, request);
        return ResponseEntity.status(result.httpStatus()).body(ApiResponse.ok(result.response()));
    }

    private static StoreContext requireContext(AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        StoreContext context = StoreContextHolder.get();
        if (context == null) {
            throw new ApiException(ErrorCode.FORBIDDEN, "缺少店铺上下文");
        }
        return context;
    }
}
