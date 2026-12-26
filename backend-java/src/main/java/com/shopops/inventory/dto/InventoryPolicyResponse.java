package com.shopops.inventory.dto;

public record InventoryPolicyResponse(
        String id,
        String storeId,
        String skuId,
        int safetyStock,
        int leadTimeDays,
        int safetyCoverDays,
        int nearStockoutDays,
        int slowMovingDays,
        int slowMovingMinAvailable,
        long version) {
}
