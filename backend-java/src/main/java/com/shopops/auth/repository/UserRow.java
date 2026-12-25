package com.shopops.auth.repository;

import java.time.LocalDateTime;

public record UserRow(
        String id,
        String username,
        String passwordHash,
        String nickname,
        String status,
        String platformRole,
        LocalDateTime deletedAt,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {

    public boolean isActive() {
        return "ACTIVE".equals(status) && deletedAt == null;
    }

    public boolean isPlatformAdmin() {
        return "PLATFORM_ADMIN".equals(platformRole);
    }
}
