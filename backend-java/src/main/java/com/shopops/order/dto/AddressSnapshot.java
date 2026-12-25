package com.shopops.order.dto;

public record AddressSnapshot(
        String recipient,
        String phone,
        String province,
        String city,
        String district,
        String detail) {
}
