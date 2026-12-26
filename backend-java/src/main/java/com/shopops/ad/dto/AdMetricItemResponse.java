package com.shopops.ad.dto;

import java.time.LocalDate;

public record AdMetricItemResponse(
        String campaignId,
        LocalDate statDate,
        long impressions,
        long clicks,
        long spendCents,
        long conversions,
        long revenueCents) {
}
