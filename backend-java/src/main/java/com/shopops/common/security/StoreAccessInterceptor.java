package com.shopops.common.security;

import com.shopops.authz.StoreAuthzService;
import com.shopops.authz.StoreMembership;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Optional;

/**
 * Enforces live X-Store-Id membership on every /api/ops/** request (D9 health/simulator excluded
 * in WebConfig). Never trusts JWT store roles; disabled/removed members lose access immediately.
 */
@Component
public class StoreAccessInterceptor implements HandlerInterceptor {
    public static final String STORE_HEADER = "X-Store-Id";

    private final StoreAuthzService storeAuthzService;
    private final SecurityAuditService securityAuditService;

    public StoreAccessInterceptor(StoreAuthzService storeAuthzService,
                                  SecurityAuditService securityAuditService) {
        this.storeAuthzService = storeAuthzService;
        this.securityAuditService = securityAuditService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        AuthenticatedUser principal = currentPrincipal();
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        String storeId = request.getHeader(STORE_HEADER);
        if (storeId == null || storeId.isBlank()) {
            throw new ApiException(ErrorCode.FORBIDDEN, "缺少 X-Store-Id 请求头");
        }
        storeId = storeId.trim();
        if (!isUuid(storeId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "X-Store-Id 格式不合法");
        }
        Optional<StoreMembership> membership = storeAuthzService.findActiveMembership(
                principal.userId(), storeId);
        if (membership.isEmpty()) {
            securityAuditService.recordAccessDenied(storeId, principal.userId(),
                    SecurityAuditService.SOURCE_OPS_API, "CROSS_STORE_ACCESS_DENIED",
                    "not_active_member", request.getRequestURI());
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        StoreContextHolder.set(new StoreContext(
                principal.userId(), storeId, membership.get().role(), principal.platformRole()));
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        StoreContextHolder.clear();
    }

    private static AuthenticatedUser currentPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return null;
        }
        Object principal = authentication.getPrincipal();
        return principal instanceof AuthenticatedUser user ? user : null;
    }

    private static boolean isUuid(String value) {
        if (value == null || value.length() != 36) {
            return false;
        }
        try {
            java.util.UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
