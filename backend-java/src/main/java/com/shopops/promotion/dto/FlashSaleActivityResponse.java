package com.shopops.promotion.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record FlashSaleActivityResponse(
        String id,
        String storeId,
        String name,
        String status,
        LocalDateTime startAt,
        LocalDateTime endAt,
        String approvalId,
        long version,
        List<FlashSaleItemResponse> items,
        LocalDateTime createdAt,
        List<FlashSaleRecordResponse> records,
        Map<String, Object> statistics,
        Map<String, Object> stats,
        Map<String, Object> recordsSummary) {
}
