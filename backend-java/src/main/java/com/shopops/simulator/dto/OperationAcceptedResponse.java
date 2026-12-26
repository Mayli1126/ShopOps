package com.shopops.simulator.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record OperationAcceptedResponse(String id, String status,
                                        @JsonProperty("trace_id") String traceId) {
}
