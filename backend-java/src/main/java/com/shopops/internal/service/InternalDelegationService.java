package com.shopops.internal.service;

import com.shopops.authz.StoreAuthzService;
import com.shopops.authz.StoreMembership;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.JwtService;
import com.shopops.common.support.OpsSupport;
import com.shopops.internal.dto.DelegationRequest;
import com.shopops.internal.dto.DelegationResult;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/** Issues run-scoped RS256 delegation tokens after live membership validation. */
@Service
public class InternalDelegationService {
    private final JwtService jwtService;
    private final StoreAuthzService authzService;
    private final DelegationConfigService configService;
    private final SecurityAuditService securityAuditService;

    public InternalDelegationService(JwtService jwtService, StoreAuthzService authzService,
                                     DelegationConfigService configService,
                                     SecurityAuditService securityAuditService) {
        this.jwtService = jwtService;
        this.authzService = authzService;
        this.configService = configService;
        this.securityAuditService = securityAuditService;
    }

    public DelegationResult issue(String userId, DelegationRequest request) {
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        String storeId = OpsSupport.requireUuid(request.storeId(), "store_id");
        String runId = OpsSupport.requireUuid(request.runId(), "run_id");
        StoreMembership membership = authzService.findActiveMembership(userId, storeId)
                .orElseThrow(() -> {
                    securityAuditService.recordAccessDenied(storeId, userId,
                            SecurityAuditService.SOURCE_OPS_API, "DELEGATION_DENIED",
                            "not_active_member", "/api/internal/auth/delegation");
                    return new ApiException(ErrorCode.FORBIDDEN, "用户不是该店铺 ACTIVE 成员");
                });
        int ttlHours = configService.ttlHours(storeId);
        long ttlSeconds = ttlHours * 3600L;
        Instant expiresAt = Instant.now().plusSeconds(ttlSeconds).truncatedTo(ChronoUnit.SECONDS);
        String token = jwtService.issueDelegationToken(userId, storeId, runId, ttlSeconds);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("store_id", storeId);
        after.put("run_id", runId);
        after.put("scope", JwtService.DELEGATION_SCOPE);
        after.put("role", membership.role());
        after.put("expires_at", expiresAt.toString());
        after.put("ttl_hours", ttlHours);
        securityAuditService.recordStoreWithRun(storeId, "USER", userId,
                SecurityAuditService.SOURCE_OPS_API, "DELEGATION", runId, "DELEGATION_ISSUED",
                null, after, null, runId);
        return new DelegationResult(token, "Bearer", expiresAt, JwtService.DELEGATION_SCOPE);
    }
}
