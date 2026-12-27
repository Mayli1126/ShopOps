package com.shopops.internal.security;

import java.time.Instant;

public record DelegationPrincipal(String userId, String storeId, String runId, String scope,
                                  String jti, Instant issuedAt, Instant expiresAt) {
}
