package com.shopops.internal.controller;

import com.shopops.authz.StoreAuthzService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.web.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * T06 /api/internal/authz/check: service-token only (D9), returns D16 role/permission decision.
 * Delegation/tools/eval internal endpoints remain unimplemented and denied in SecurityConfig.
 */
@RestController
@RequestMapping("/api/internal/authz")
public class InternalAuthzController {
    private final StoreAuthzService storeAuthzService;
    private final String serviceToken;

    public InternalAuthzController(StoreAuthzService storeAuthzService,
                                   @Value("${shopops.service-token:}") String serviceToken) {
        this.storeAuthzService = storeAuthzService;
        this.serviceToken = serviceToken;
    }

    @PostMapping("/check")
    public ResponseEntity<ApiResponse<AuthzCheckResponse>> check(
            @RequestHeader(value = "X-Service-Token", required = false) String providedToken,
            @Valid @RequestBody AuthzCheckRequest request) {
        verifyServiceToken(providedToken);
        requireUuid(request.userId(), "user_id");
        requireUuid(request.storeId(), "store_id");
        StoreAuthzService.AuthzDecision decision =
                storeAuthzService.check(request.userId(), request.storeId(), request.permission());
        return ResponseEntity.ok(ApiResponse.ok(new AuthzCheckResponse(
                decision.allowed(), decision.roles(), request.storeId(), request.userId())));
    }

    private void verifyServiceToken(String providedToken) {
        if (serviceToken == null || serviceToken.isBlank()
                || providedToken == null || providedToken.isBlank()) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        boolean matches = MessageDigest.isEqual(
                serviceToken.getBytes(StandardCharsets.UTF_8),
                providedToken.getBytes(StandardCharsets.UTF_8));
        if (!matches) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
    }

    private static void requireUuid(String value, String field) {
        try {
            UUID.fromString(value);
        } catch (RuntimeException ex) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Invalid UUID",
                    Map.of("field", field));
        }
    }

    public record AuthzCheckRequest(
            @NotBlank(message = "user_id 不能为空") String userId,
            @NotBlank(message = "store_id 不能为空") String storeId,
            String permission) {
    }

    public record AuthzCheckResponse(boolean allowed, List<String> roles,
                                     String storeId, String userId) {
    }
}
