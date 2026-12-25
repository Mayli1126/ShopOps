package com.shopops.store.repository;

import java.time.LocalDateTime;

public record StoreRow(
        String id,
        String ownerId,
        String name,
        String timezone,
        String status,
        String storeType,
        String seedVersion,
        String evalRunId,
        LocalDateTime deletedAt,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {

    public boolean isActive() {
        return "ACTIVE".equals(status) && deletedAt == null;
    }
}
