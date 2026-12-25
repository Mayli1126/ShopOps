package com.shopops.order.dto;

public record AddressRequest(
        String recipient,
        String phone,
        String province,
        String city,
        String district,
        String detail,
        Boolean isDefault) {
}
