package com.shopops.inventory.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.util.List;

public record InventoryResponse(
        String id,
        String storeId,
        String skuId,
        long onHand,
        long reserved,
        long locked,
        long available,
        long version,
        LocalDateTime updatedAt,
        String skuCode,
        String productId,
        String productTitle,
        JsonNode specJson,
        Long suggestedQty,
        Double sellableDays,
        @JsonProperty("paid_qty_7d") Long paidQty7d,
        @JsonProperty("net_sales_qty_7d") Long netSalesQty7d,
        @JsonProperty("avg_daily_net_sales_7d") Double avgDailyNetSales7d,
        Long onOrderQty,
        Long targetStock,
        List<String> alertTypes) {
}
