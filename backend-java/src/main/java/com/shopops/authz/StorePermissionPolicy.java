package com.shopops.authz;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * D16/D18 role-to-permission matrix. STORE_ADMIN owns all store business permissions (self-approval
 * is checked separately); OPS/CS/APPROVER keep their role boundaries; PLATFORM_ADMIN has no store
 * permission and consumers have no membership.
 */
public final class StorePermissionPolicy {
    private static final Map<StoreRole, Set<Permission>> MATRIX = buildMatrix();

    private StorePermissionPolicy() {
    }

    public static boolean allows(StoreRole role, Permission permission) {
        if (role == null || permission == null) {
            return false;
        }
        return MATRIX.getOrDefault(role, Set.of()).contains(permission);
    }

    public static Set<Permission> permissions(StoreRole role) {
        return MATRIX.getOrDefault(role, Set.of());
    }

    private static Map<StoreRole, Set<Permission>> buildMatrix() {
        Map<StoreRole, Set<Permission>> matrix = new EnumMap<>(StoreRole.class);
        matrix.put(StoreRole.STORE_ADMIN, Collections.unmodifiableSet(EnumSet.allOf(Permission.class)));

        Set<Permission> ops = EnumSet.of(
                Permission.STORE_READ,
                Permission.STORE_MEMBER_READ,
                Permission.STORE_CONFIG_READ,
                Permission.AUDIT_READ,
                Permission.OPS_READ,
                Permission.DRAFT_WRITE,
                Permission.HIGH_RISK_PROPOSE,
                Permission.CONFIRMATION_DECIDE,
                Permission.SUPPORT_HANDLE);
        matrix.put(StoreRole.OPS, Collections.unmodifiableSet(ops));

        Set<Permission> cs = EnumSet.of(
                Permission.STORE_READ,
                Permission.STORE_MEMBER_READ,
                Permission.STORE_CONFIG_READ,
                Permission.AUDIT_READ,
                Permission.OPS_READ,
                Permission.REFUND_COMPENSATION_PROPOSE,
                Permission.CONFIRMATION_DECIDE,
                Permission.SUPPORT_HANDLE);
        matrix.put(StoreRole.CS, Collections.unmodifiableSet(cs));

        Set<Permission> approver = EnumSet.of(
                Permission.STORE_READ,
                Permission.STORE_MEMBER_READ,
                Permission.STORE_CONFIG_READ,
                Permission.AUDIT_READ,
                Permission.OPS_READ,
                Permission.APPROVAL_DECIDE,
                Permission.CONFIRMATION_DECIDE);
        matrix.put(StoreRole.APPROVER, Collections.unmodifiableSet(approver));
        return Collections.unmodifiableMap(matrix);
    }
}
