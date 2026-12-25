package com.shopops.common.security;

/** Per-request store context set after live X-Store-Id membership validation. */
public record StoreContext(String userId, String storeId, String role, String platformRole) {
}
