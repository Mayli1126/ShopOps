package com.shopops.order.dto;

import jakarta.validation.constraints.NotBlank;

public record OrderAddressUpdateRequest(
        @NotBlank(message = "address_id 不能为空") String addressId) {
}
