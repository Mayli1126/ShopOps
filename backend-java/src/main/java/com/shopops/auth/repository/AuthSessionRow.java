package com.shopops.auth.repository;

import java.time.LocalDateTime;

public record AuthSessionRow(
        String id,
        String userId,
        String refreshTokenHash,
        LocalDateTime expiresAt,
        LocalDateTime revokedAt,
        LocalDateTime lastUsedAt,
        String userAgent,
        String ip,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {

    public boolean isActive(LocalDateTime now) {
        return revokedAt == null && expiresAt != null && expiresAt.isAfter(now);
    }
}
