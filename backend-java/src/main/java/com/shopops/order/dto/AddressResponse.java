package com.shopops.order.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record AddressResponse(
        String id,
        String userId,
        String recipient,
        String phone,
        String province,
        String city,
        String district,
        String detail,
        boolean isDefault,
        LocalDateTime createdAt) {
}
