package com.shopops.order.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record OrderItemResponse(
        String id,
        String orderId,
        String productId,
        String skuId,
        String titleSnapshot,
        JsonNode specSnapshotJson,
        long unitPriceCents,
        int quantity,
        long lineAmountCents,
        long discountShareCents,
        long paidAmountCents,
        String activityId,
        String flashSaleRecordId) {
}
