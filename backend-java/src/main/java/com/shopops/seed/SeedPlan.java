package com.shopops.seed;

import java.util.List;
import java.util.Map;

/**
 * In-memory deterministic seed plan for T05 base data. Stable business keys are carried in the
 * plan; database UUIDv7 IDs are assigned by the writer so IDs may differ while business values
 * remain reproducible.
 */
public record SeedPlan(
        String seedVersion,
        long randomSeed,
        int storeCount,
        int productsPerStore,
        int minSkusPerProduct,
        int maxSkusPerProduct,
        List<SeedUser> users,
        List<SeedStore> stores,
        List<SeedStoreMember> storeMembers,
        List<SeedCategory> categories,
        List<SeedProduct> products,
        List<SeedInventory> inventories,
        List<SeedInventoryLog> inventoryLogs,
        List<SeedInventoryPolicy> inventoryPolicies,
        List<SeedStoreConfig> storeConfigs) {

    public record SeedUser(String username, String nickname, String platformRole, String status) {
    }

    public record SeedStore(String storeKey, String name, String timezone, String status,
                            String storeType, String seedVersion, String ownerUsername) {
    }

    public record SeedStoreMember(String storeKey, String username, String role, String status) {
    }

    public record SeedCategory(String categoryKey, String name, String parentKey, String status, int sortNo) {
    }

    public record SeedProduct(
            String storeKey,
            String spuCode,
            String categoryKey,
            String title,
            String brand,
            String description,
            List<String> sellingPoints,
            List<String> images,
            String status,
            int currentVersionNo,
            String complianceStatus,
            String riskLevel,
            String createdByUsername,
            String templateKey,
            String templateSource,
            String seedVersion,
            List<SeedSku> skus) {
    }

    public record SeedSku(
            String storeKey,
            String productSpuCode,
            String skuCode,
            Map<String, String> spec,
            long priceCents,
            long costCents,
            String status) {
    }

    public record SeedInventory(String storeKey, String skuCode, long onHand, long reserved, long locked) {
    }

    public record SeedInventoryLog(
            String storeKey,
            String skuCode,
            String changeType,
            long deltaOnHand,
            long deltaReserved,
            long deltaLocked,
            long beforeOnHand,
            long beforeReserved,
            long beforeLocked,
            long afterOnHand,
            long afterReserved,
            long afterLocked,
            String bizType,
            String source,
            String traceId,
            String operatorUsername) {
    }

    public record SeedInventoryPolicy(
            String storeKey,
            String skuCode,
            int safetyStock,
            int leadTimeDays,
            int safetyCoverDays,
            int nearStockoutDays,
            int slowMovingDays,
            int slowMovingMinAvailable) {
    }

    public record SeedStoreConfig(String storeKey, String configType, String configJson,
                                  String updatedByUsername) {
    }
}
