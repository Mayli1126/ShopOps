package com.shopops.ad.service;

import com.shopops.ad.dto.AdMetricItemResponse;
import com.shopops.ad.repository.AdMetricsRepository;
import com.shopops.ad.repository.AdRows.AdMetricRow;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.support.OpsSupport;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** D26 ad performance aggregation and fixed CTR/CPC/CVR/ROAS formulas. */
@Service
public class AdMetricsService {
    private static final Set<String> ALLOWED_METRICS = Set.of(
            "impressions", "clicks", "spend_cents", "conversions", "revenue_cents",
            "ctr", "cpc", "cvr", "roas");

    private final AdMetricsRepository metricsRepository;
    private final OpsSupport support;

    public AdMetricsService(AdMetricsRepository metricsRepository, OpsSupport support) {
        this.metricsRepository = metricsRepository;
        this.support = support;
    }

    public Map<String, Object> performance(String userId, String storeId, String fromRaw,
                                           String toRaw, String campaignIdRaw,
                                           String productIdRaw, String metricsRaw) {
        support.requireRead(userId, storeId);
        LocalDate from = fromRaw == null || fromRaw.isBlank() ? null
                : OpsSupport.parseDateOrDateTime(fromRaw, "from");
        LocalDate to = toRaw == null || toRaw.isBlank() ? null
                : OpsSupport.parseDateOrDateTime(toRaw, "to");
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "from 不能晚于 to",
                    Map.of("field", "from"));
        }
        String campaignId = OpsSupport.optionalUuid(campaignIdRaw, "campaign_id");
        String productId = OpsSupport.optionalUuid(productIdRaw, "product_id");
        String requestedMetrics = validateMetrics(metricsRaw);
        List<AdMetricRow> rows = metricsRepository.list(storeId, from, to, campaignId, productId);
        List<AdMetricItemResponse> items = rows.stream().map(row -> new AdMetricItemResponse(
                row.campaignId(), row.statDate(), row.impressions(), row.clicks(),
                row.spendCents(), row.conversions(), row.revenueCents())).toList();
        Map<String, Object> summary = summarize(rows);
        if (requestedMetrics != null) {
            summary.put("requested_metrics", requestedMetrics);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("summary", summary);
        result.put("metric_scope", "PLATFORM_REPORTED");
        result.put("reconciles_with_order_gmv", false);
        return result;
    }

    public Map<String, Object> summaryForCampaign(String storeId, String campaignId) {
        return summarize(metricsRepository.listByCampaign(storeId, campaignId));
    }

    public Map<String, Object> summarize(List<AdMetricRow> rows) {
        long impressions = 0L;
        long clicks = 0L;
        long spend = 0L;
        long conversions = 0L;
        long revenue = 0L;
        for (AdMetricRow row : rows) {
            impressions += row.impressions();
            clicks += row.clicks();
            spend += row.spendCents();
            conversions += row.conversions();
            revenue += row.revenueCents();
        }
        List<String> flags = new ArrayList<>();
        Map<String, String> zeroFlags = new LinkedHashMap<>();
        Double ctr;
        if (impressions == 0) {
            ctr = null;
            flags.add("NO_IMPRESSIONS");
            zeroFlags.put("ctr", "NO_IMPRESSIONS");
        } else {
            ctr = clicks / (double) impressions;
        }
        Double cpc;
        Double cvr;
        if (clicks == 0) {
            cpc = null;
            cvr = null;
            flags.add("NO_CLICKS");
            zeroFlags.put("cpc", "NO_CLICKS");
            zeroFlags.put("cvr", "NO_CLICKS");
        } else {
            cpc = spend / (double) clicks;
            cvr = conversions / (double) clicks;
        }
        Double roas;
        if (spend == 0) {
            roas = null;
            flags.add("NO_SPEND");
            zeroFlags.put("roas", "NO_SPEND");
        } else {
            roas = revenue / (double) spend;
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("impressions", impressions);
        summary.put("clicks", clicks);
        summary.put("spend_cents", spend);
        summary.put("conversions", conversions);
        summary.put("revenue_cents", revenue);
        summary.put("ctr", ctr);
        summary.put("cpc", cpc);
        summary.put("cvr", cvr);
        summary.put("roas", roas);
        summary.put("flags", flags);
        summary.put("markers", List.copyOf(flags));
        summary.put("zero_denominator_flags", zeroFlags);
        summary.put("metric_scope", "PLATFORM_REPORTED");
        summary.put("reconciles_with_order_gmv", false);
        summary.put("note", "平台上报口径，不与订单 GMV 对账");
        return summary;
    }

    private String validateMetrics(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        Set<String> values = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String value = part.trim().toLowerCase();
            if (value.isEmpty()) {
                continue;
            }
            if (!ALLOWED_METRICS.contains(value)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "metrics 包含不支持的指标",
                        Map.of("field", "metrics"));
            }
            values.add(value);
        }
        return values.isEmpty() ? null : String.join(",", values);
    }
}
