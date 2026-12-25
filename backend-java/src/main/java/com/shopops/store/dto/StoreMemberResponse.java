package com.shopops.store.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record StoreMemberResponse(
        String id,
        String storeId,
        String userId,
        String role,
        String status) {
}
