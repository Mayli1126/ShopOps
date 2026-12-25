package com.shopops.order.dto;

import java.util.List;

public record CheckoutRequest(
        String storeId,
        List<String> cartItemIds,
        String addressId,
        String couponId) {
}
