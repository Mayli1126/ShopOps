package com.shopops.authz;

/**
 * Active store membership resolved live from store_members + stores + users.
 * Exactly one role per member (D18).
 */
public record StoreMembership(String userId, String storeId, String storeName, String role) {
    public StoreRole storeRole() {
        return StoreRole.from(role);
    }
}
