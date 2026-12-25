package com.shopops.common.security;

import java.time.Instant;

/** Authenticated principal derived from a verified access JWT and live ACTIVE user row. */
public record AuthenticatedUser(
        String userId,
        String username,
        String platformRole,
        String jti,
        Instant expiresAt) {
}
