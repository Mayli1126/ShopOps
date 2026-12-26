package com.shopops.inventory.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

public record InventoryAlertResponse(
        String id,
        String storeId,
        String skuId,
        String alertType,
        String status,
        String severity,
        JsonNode evidenceJson,
        String activeKey,
        LocalDateTime openedAt,
        LocalDateTime closedAt,
        String closeReason,
        LocalDateTime acknowledgedAt) {
}
