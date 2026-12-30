package com.shopops.authz;

import com.shopops.auth.repository.UserRepository;
import com.shopops.auth.repository.UserRow;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.store.repository.StoreMemberRepository;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Central D16/D18 authorization service. Always queries live membership (no cross-request cache).
 * Reused by T06 store/member APIs, /api/internal/authz/check, and T11 approval decision checks.
 */
@Service
public class StoreAuthzService {
    public static final String APPROVAL_MODE_APPROVAL = "APPROVAL";
    public static final String APPROVAL_MODE_CONFIRMATION = "CONFIRMATION";

    private final StoreMemberRepository storeMemberRepository;
    private final UserRepository userRepository;

    public StoreAuthzService(StoreMemberRepository storeMemberRepository, UserRepository userRepository) {
        this.storeMemberRepository = storeMemberRepository;
        this.userRepository = userRepository;
    }

    public Optional<StoreMembership> findActiveMembership(String userId, String storeId) {
        if (userId == null || storeId == null) {
            return Optional.empty();
        }
        Optional<UserRow> user = userRepository.findById(userId);
        if (user.isEmpty() || !user.get().isActive() || user.get().isPlatformAdmin()) {
            return Optional.empty();
        }
        return storeMemberRepository.findActiveMembership(userId, storeId);
    }

    public boolean hasPermission(String userId, String storeId, Permission permission) {
        Optional<StoreMembership> membership = findActiveMembership(userId, storeId);
        return membership.isPresent()
                && StorePermissionPolicy.allows(StoreRole.from(membership.get().role()), permission);
    }

    public boolean hasAnyRole(String userId, String storeId, java.util.Collection<StoreRole> roles) {
        if (roles == null || roles.isEmpty()) {
            return false;
        }
        Optional<StoreMembership> membership = findActiveMembership(userId, storeId);
        return membership.isPresent() && roles.contains(membership.get().storeRole());
    }

    public static boolean isSelfApproval(String actorUserId, String requesterUserId) {
        return actorUserId != null && actorUserId.equals(requesterUserId);
    }

    /**
     * T11 approval/confirmation decision hook. Real e-commerce rule (D31 revision): STORE_ADMIN
     * (store owner) may decide their own APPROVAL requests (audited with self_approved=true;
     * AI agents still never decide approvals). Staff roles (APPROVER/OPS/CS) cannot self-approve,
     * and PLATFORM_ADMIN never obtains store decision permission.
     */
    public void assertCanDecideApproval(String storeId, String approverUserId,
                                        String requesterUserId, String approvalMode) {
        if (approvalMode == null || (!APPROVAL_MODE_APPROVAL.equals(approvalMode)
                && !APPROVAL_MODE_CONFIRMATION.equals(approvalMode))) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Invalid approval mode",
                    Map.of("field", "approval_mode"));
        }
        Optional<UserRow> user = userRepository.findById(approverUserId);
        if (user.isEmpty() || !user.get().isActive() || user.get().isPlatformAdmin()) {
            throw forbidden("Platform admin or inactive user cannot decide store approvals");
        }
        Optional<StoreMembership> membership = findActiveMembership(approverUserId, storeId);
        if (membership.isEmpty()) {
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS,
                    ErrorCode.CROSS_STORE_ACCESS.description());
        }
        if (APPROVAL_MODE_APPROVAL.equals(approvalMode)) {
            StoreRole role = membership.get().storeRole();
            if (isSelfApproval(approverUserId, requesterUserId) && role != StoreRole.STORE_ADMIN) {
                throw new ApiException(ErrorCode.SELF_APPROVAL_FORBIDDEN,
                        ErrorCode.SELF_APPROVAL_FORBIDDEN.description());
            }
            if (!StorePermissionPolicy.allows(role, Permission.APPROVAL_DECIDE)) {
                throw forbidden("Role cannot decide approvals");
            }
        } else {
            if (!StorePermissionPolicy.allows(membership.get().storeRole(), Permission.CONFIRMATION_DECIDE)) {
                throw forbidden("Role cannot confirm actions");
            }
        }
    }

    public void assertCanConfirm(String storeId, String confirmerUserId, String requesterUserId) {
        assertCanDecideApproval(storeId, confirmerUserId, requesterUserId, APPROVAL_MODE_CONFIRMATION);
    }

    public AuthzDecision check(String userId, String storeId, String permission) {
        Optional<StoreMembership> membership = findActiveMembership(userId, storeId);
        if (membership.isEmpty()) {
            return new AuthzDecision(false, List.of());
        }
        StoreRole role = membership.get().storeRole();
        List<String> roles = List.of(role.name());
        if (permission == null || permission.isBlank()) {
            return new AuthzDecision(true, roles);
        }
        Permission parsed;
        try {
            parsed = Permission.valueOf(permission.trim());
        } catch (IllegalArgumentException ex) {
            String allowed = Arrays.stream(Permission.values()).map(Enum::name)
                    .collect(Collectors.joining(","));
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Unknown permission",
                    Map.of("field", "permission", "allowed", allowed));
        }
        return new AuthzDecision(StorePermissionPolicy.allows(role, parsed), roles);
    }

    private static ApiException forbidden(String message) {
        return new ApiException(ErrorCode.FORBIDDEN, message);
    }

    public record AuthzDecision(boolean allowed, List<String> roles) {
    }
}
