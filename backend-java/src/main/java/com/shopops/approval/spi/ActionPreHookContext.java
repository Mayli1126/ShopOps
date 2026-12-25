package com.shopops.approval.spi;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

public record ActionPreHookContext(
        String storeId,
        String requesterUserId,
        String idempotencyKey,
        String requestKey,
        JsonNode rawParams,
        String summary,
        JsonNode evidence,
        LocalDateTime now) {
}
