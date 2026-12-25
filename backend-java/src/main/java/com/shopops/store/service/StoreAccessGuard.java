package com.shopops.store.service;

import com.shopops.authz.StoreMembership;
import com.shopops.authz.StoreRole;
import com.shopops.authz.StoreAuthzService;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Store path/context access checks with audit for cross-store and insufficient-role denials.
 * Non-members and missing stores both map to CROSS_STORE_ACCESS (Q11: no existence leak).
 */
@Component
public class StoreAccessGuard {
    private final StoreAuthzService storeAuthzService;
    private final SecurityAuditService securityAuditService;

    public StoreAccessGuard(StoreAuthzService storeAuthzService,
                            SecurityAuditService securityAuditService) {
        this.storeAuthzService = storeAuthzService;
        this.securityAuditService = securityAuditService;
    }

    public StoreMembership requireActiveMember(String userId, String storeId, String source) {
        if (!isUuid(storeId)) {
            deny(null, userId, source, "CROSS_STORE_ACCESS_DENIED", "invalid_store_id");
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        Optional<StoreMembership> membership = storeAuthzService.findActiveMembership(userId, storeId);
        if (membership.isEmpty()) {
            deny(storeId, userId, source, "CROSS_STORE_ACCESS_DENIED", "not_active_member");
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        return membership.get();
    }

    public StoreMembership requireStoreAdmin(String userId, String storeId, String source) {
        StoreMembership membership = requireActiveMember(userId, storeId, source);
        if (!StoreRole.STORE_ADMIN.name().equals(membership.role())) {
            deny(storeId, userId, source, "ACCESS_DENIED", "store_admin_required");
            throw new ApiException(ErrorCode.FORBIDDEN, ErrorCode.FORBIDDEN.description());
        }
        return membership;
    }

    public void deny(String storeId, String userId, String source, String action, String reason) {
        securityAuditService.recordAccessDenied(storeId, userId, source, action, reason, null);
    }

    public static boolean isUuid(String value) {
        if (value == null || value.length() != 36) {
            return false;
        }
        try {
            UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    public static void requireUuid(String value, String field) {
        if (!isUuid(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Invalid UUID",
                    Map.of("field", field));
        }
    }
}
