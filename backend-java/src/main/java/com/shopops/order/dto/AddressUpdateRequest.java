package com.shopops.order.dto;

public record AddressUpdateRequest(
        String recipient,
        String phone,
        String province,
        String city,
        String district,
        String detail,
        Boolean isDefault) {
}
