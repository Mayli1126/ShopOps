package com.shopops.inventory.dto;

public record InventoryPolicyUpdateRequest(
        Integer safetyStock,
        Integer leadTimeDays,
        Integer safetyCoverDays,
        Integer nearStockoutDays,
        Integer slowMovingDays,
        Integer slowMovingMinAvailable,
        Long expectedVersion) {
}
