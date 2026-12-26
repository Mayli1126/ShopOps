package com.shopops.simulator.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record StoreConfigResponse(
        String id,
        String storeId,
        String configType,
        Map<String, Object> configJson,
        long version,
        String updatedBy,
        LocalDateTime updatedAt) {
}
