package com.shopops.ad.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record AdCampaignResponse(
        String id,
        String storeId,
        String productId,
        String name,
        String status,
        long budgetCents,
        BigDecimal targetRoas,
        LocalDateTime startAt,
        LocalDateTime endAt,
        String approvalId,
        long version) {
}
