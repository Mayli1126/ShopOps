package com.shopops.store.service;

import com.shopops.store.repository.StoreMemberRow;

/**
 * Extension point for T11: removing a member with unfinished high-risk approvals must be handled
 * or transferred (HTTP 409 STATE_CONFLICT). T06 registers no guard implementation.
 */
public interface MemberRemovalGuard {
    void beforeRemove(String storeId, StoreMemberRow member);
}
