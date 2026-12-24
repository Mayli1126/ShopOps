package com.shopops.common.idempotency;

import java.time.LocalDateTime;

public record IdempotencyBeginCommand(
        String storeId,
        String scope,
        String key,
        String requestHash,
        String resourceType,
        String resourceId,
        LocalDateTime expiresAt) {
}
