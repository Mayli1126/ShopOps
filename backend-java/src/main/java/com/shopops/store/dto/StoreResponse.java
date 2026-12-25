package com.shopops.store.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record StoreResponse(
        String id,
        String ownerId,
        String name,
        String timezone,
        String status,
        String storeType,
        String seedVersion,
        String evalRunId,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
