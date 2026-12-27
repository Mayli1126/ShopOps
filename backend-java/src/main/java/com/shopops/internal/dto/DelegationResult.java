package com.shopops.internal.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

public record DelegationResult(
        @JsonProperty("delegation_token") String delegationToken,
        @JsonProperty("token_type") String tokenType,
        @JsonProperty("expires_at") Instant expiresAt,
        String scope) {
}
