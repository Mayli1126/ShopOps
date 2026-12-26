package com.shopops.ad.dto;

import java.math.BigDecimal;

public record AdCampaignCreateRequest(
        String productId,
        String name,
        Long budgetCents,
        BigDecimal targetRoas,
        String startAt,
        String endAt) {
}
