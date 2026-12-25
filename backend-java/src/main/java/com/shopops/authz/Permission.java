package com.shopops.authz;

/**
 * Coarse store capabilities derived from IMP §7.6 and D16/D18. Fine-grained action/tool checks
 * combine these with Action Registry/Tool Registry required_roles via hasAnyRole.
 */
public enum Permission {
    STORE_READ,
    STORE_UPDATE,
    STORE_MEMBER_READ,
    STORE_MEMBER_MANAGE,
    STORE_CONFIG_READ,
    STORE_CONFIG_WRITE,
    AUDIT_READ,
    OPS_READ,
    DRAFT_WRITE,
    HIGH_RISK_PROPOSE,
    REFUND_COMPENSATION_PROPOSE,
    APPROVAL_DECIDE,
    CONFIRMATION_DECIDE,
    SUPPORT_HANDLE
}
