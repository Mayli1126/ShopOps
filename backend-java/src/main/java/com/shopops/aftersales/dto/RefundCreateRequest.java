package com.shopops.aftersales.dto;

import java.util.List;

public record RefundCreateRequest(
        String refundType,
        List<RefundItemRequest> items,
        String reasonCode,
        String reasonText) {

    public record RefundItemRequest(String orderItemId) {
    }
}
