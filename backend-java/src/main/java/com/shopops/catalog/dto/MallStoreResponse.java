package com.shopops.catalog.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record MallStoreResponse(
        String id,
        String name,
        String timezone,
        String status,
        String storeType,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
