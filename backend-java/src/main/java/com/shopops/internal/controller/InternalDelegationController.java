package com.shopops.internal.controller;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.web.ApiResponse;
import com.shopops.internal.dto.DelegationRequest;
import com.shopops.internal.dto.DelegationResult;
import com.shopops.internal.service.InternalAuthSupport;
import com.shopops.internal.service.InternalDelegationService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/internal/auth")
public class InternalDelegationController {
    private final InternalDelegationService delegationService;
    private final InternalAuthSupport authSupport;

    public InternalDelegationController(InternalDelegationService delegationService,
                                        InternalAuthSupport authSupport) {
        this.delegationService = delegationService;
        this.authSupport = authSupport;
    }

    @PostMapping("/delegation")
    public ApiResponse<DelegationResult> issue(
            @AuthenticationPrincipal AuthenticatedUser principal,
            @RequestHeader(value = "X-Service-Token", required = false) String serviceToken,
            @RequestBody DelegationRequest request) {
        authSupport.verifyServiceToken(serviceToken);
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return ApiResponse.ok(delegationService.issue(principal.userId(), request));
    }
}
