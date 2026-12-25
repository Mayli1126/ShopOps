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
        LocalDateTime now,
        String approvalId) {

    /** Backward-compatible constructor for pre-T12 callers/tests. */
    public ActionPreHookContext(String storeId, String requesterUserId, String idempotencyKey,
                                String requestKey, JsonNode rawParams, String summary,
                                JsonNode evidence, LocalDateTime now) {
        this(storeId, requesterUserId, idempotencyKey, requestKey, rawParams, summary, evidence,
                now, null);
    }
}
