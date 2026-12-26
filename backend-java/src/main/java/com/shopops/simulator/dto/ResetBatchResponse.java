package com.shopops.simulator.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public record ResetBatchResponse(
        String id,
        String batchId,
        String scope,
        List<String> storeIdsJson,
        String status,
        String requestedBy,
        @JsonProperty("phase_a_started_at") LocalDateTime phaseAStartedAt,
        @JsonProperty("phase_a_finished_at") LocalDateTime phaseAFinishedAt,
        @JsonProperty("phase_b_started_at") LocalDateTime phaseBStartedAt,
        @JsonProperty("phase_b_finished_at") LocalDateTime phaseBFinishedAt,
        Map<String, Object> errorJson) {
}
