package com.shopops.catalog.repository;

import java.time.LocalDateTime;

/** Internal JDBC row records for T07 catalog read queries. */
public final class CatalogRows {
    private CatalogRows() {
    }

    public record MallStoreRow(String id, String name, String timezone, String status,
                               String storeType, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record CategoryRow(String id, String name, String parentId, int sortNo, String status) {
    }

    public record MallProductRow(String id, String storeId, String categoryId, String title,
                                 String brand, String description, String sellingPointsJson,
                                 String imagesJson, String status, Long minPriceCents,
                                 LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record MallProductLookup(String id, String storeId, String categoryId, String title,
                                    String brand, String description, String sellingPointsJson,
                                    String imagesJson, String status, LocalDateTime deletedAt,
                                    LocalDateTime createdAt, LocalDateTime updatedAt,
                                    String storeStatus, LocalDateTime storeDeletedAt,
                                    String storeType) {
    }

    public record MallSkuRow(String id, String productId, String skuCode, String specJson,
                             long priceCents, String status, Long onHand, Long reserved,
                             Long locked) {
    }

    public record OpsProductRow(String id, String storeId, String spuCode, String categoryId,
                                String title, String brand, String description,
                                String sellingPointsJson, String imagesJson, String status,
                                int currentVersionNo, String complianceStatus, String riskLevel,
                                long version, Long minPriceCents, LocalDateTime deletedAt,
                                LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record OpsSkuRow(String id, String storeId, String productId, String skuCode,
                            String specJson, long priceCents, long costCents, String status,
                            long version, LocalDateTime deletedAt, Long onHand, Long reserved,
                            Long locked) {
    }

    public record ComplianceCheckRow(String id, String storeId, String productId, int versionNo,
                                     String status, String issuesJson, String checkerVersion,
                                     LocalDateTime checkedAt) {
    }

    public record ProductVersionRow(String id, String productId, int versionNo, String snapshotJson,
                                    String complianceJson, String operatorId, String source,
                                    LocalDateTime createdAt) {
    }
}
