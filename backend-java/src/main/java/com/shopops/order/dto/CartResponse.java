package com.shopops.order.dto;

import java.util.List;

public record CartResponse(
        String id,
        String storeId,
        String userId,
        List<CartItemResponse> items,
        long totalItemCents,
        long selectedAmountCents,
        int itemCount) {
}
