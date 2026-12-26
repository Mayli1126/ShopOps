package com.shopops.ad.dto;

import java.time.LocalDateTime;
import java.util.List;

public record AdImportBatchResponse(
        String id,
        String storeId,
        String fileName,
        String fileSha256,
        String importMode,
        String status,
        int totalRows,
        int appliedRows,
        int skippedRows,
        int errorRows,
        List<AdImportErrorResponse> errors,
        LocalDateTime createdAt,
        LocalDateTime finishedAt) {
}
