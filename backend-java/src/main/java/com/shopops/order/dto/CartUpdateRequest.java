package com.shopops.order.dto;

public record CartUpdateRequest(Integer quantity, Boolean selected) {
}
