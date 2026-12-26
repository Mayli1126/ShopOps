package com.shopops.ad.repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

public final class AdRows {
    private AdRows() {
    }

    public record AdCampaignRow(String id, String storeId, String productId, String name,
                                String status, long budgetCents, BigDecimal targetRoas,
                                LocalDateTime startAt, LocalDateTime endAt, String approvalId,
                                long version, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record AdMetricRow(String id, String storeId, String campaignId, LocalDate statDate,
                              long impressions, long clicks, long spendCents, long conversions,
                              long revenueCents, String importBatchId, LocalDateTime createdAt,
                              LocalDateTime updatedAt) {
    }

    public record AdFindingRow(String id, String storeId, String campaignId, String anomalyType,
                               LocalDate statDate, String severity, String evidenceJson,
                               String status, String activeKey, long version,
                               LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record AdImportBatchRow(String id, String storeId, String fileName, String fileSha256,
                                   String importMode, String status, int totalRows,
                                   int appliedRows, int skippedRows, int errorRows,
                                   String storagePath, String createdBy, LocalDateTime finishedAt,
                                   LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record AdImportErrorRow(String id, String storeId, String batchId, int rowNo,
                                   String errorCode, String message, String rawRowJson,
                                   LocalDateTime createdAt) {
    }
}
