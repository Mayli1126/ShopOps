package com.shopops.authz;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorePermissionPolicyTest {

    @Test
    void d16MatrixKeepsAdminFullAndRoleBoundaries() {
        for (Permission permission : Permission.values()) {
            assertTrue(StorePermissionPolicy.allows(StoreRole.STORE_ADMIN, permission));
        }
        assertTrue(StorePermissionPolicy.allows(StoreRole.OPS, Permission.DRAFT_WRITE));
        assertTrue(StorePermissionPolicy.allows(StoreRole.OPS, Permission.HIGH_RISK_PROPOSE));
        assertFalse(StorePermissionPolicy.allows(StoreRole.OPS, Permission.APPROVAL_DECIDE));
        assertFalse(StorePermissionPolicy.allows(StoreRole.OPS, Permission.STORE_MEMBER_MANAGE));

        assertTrue(StorePermissionPolicy.allows(StoreRole.CS, Permission.REFUND_COMPENSATION_PROPOSE));
        assertTrue(StorePermissionPolicy.allows(StoreRole.CS, Permission.SUPPORT_HANDLE));
        assertFalse(StorePermissionPolicy.allows(StoreRole.CS, Permission.DRAFT_WRITE));
        assertFalse(StorePermissionPolicy.allows(StoreRole.CS, Permission.APPROVAL_DECIDE));

        assertTrue(StorePermissionPolicy.allows(StoreRole.APPROVER, Permission.APPROVAL_DECIDE));
        assertFalse(StorePermissionPolicy.allows(StoreRole.APPROVER, Permission.DRAFT_WRITE));
        assertFalse(StorePermissionPolicy.allows(StoreRole.APPROVER, Permission.STORE_MEMBER_MANAGE));
    }
}
