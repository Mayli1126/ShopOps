package com.shopops.store.repository;

import java.time.LocalDateTime;

public record StoreMemberRow(
        String id,
        String storeId,
        String userId,
        String role,
        String status,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {

    public boolean isActive() {
        return "ACTIVE".equals(status);
    }
}
