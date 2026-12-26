package com.shopops.ad.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.ad.dto.AdFindingResponse;
import com.shopops.ad.repository.AdCampaignRepository;
import com.shopops.ad.repository.AdFindingRepository;
import com.shopops.ad.repository.AdMetricsRepository;
import com.shopops.ad.repository.AdRows.AdCampaignRow;
import com.shopops.ad.repository.AdRows.AdFindingRow;
import com.shopops.ad.repository.AdRows.AdMetricRow;
import com.shopops.ad.service.AdConfigService.AdConfig;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** D26 deterministic §5.6 ad anomaly findings with active_key dedupe and evidence. */
@Service
public class AdFindingService {
    public static final Set<String> TYPES = Set.of(
            "NO_CONVERSION_SPEND", "LOW_ROAS", "CTR_DROP", "CPC_SPIKE", "OUT_OF_STOCK_AD");
    public static final Set<String> STATUSES = Set.of("OPEN", "ACKNOWLEDGED", "CLOSED");

    private final AdFindingRepository findingRepository;
    private final AdCampaignRepository campaignRepository;
    private final AdMetricsRepository metricsRepository;
    private final AdConfigService configService;
    private final OpsSupport support;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public AdFindingService(AdFindingRepository findingRepository,
                            AdCampaignRepository campaignRepository,
                            AdMetricsRepository metricsRepository,
                            AdConfigService configService,
                            OpsSupport support,
                            SecurityAuditService securityAuditService,
                            OutboxEventService outboxEventService,
                            ObjectMapper objectMapper,
                            JdbcTemplate jdbcTemplate,
                            PlatformTransactionManager transactionManager) {
        this.findingRepository = findingRepository;
        this.campaignRepository = campaignRepository;
        this.metricsRepository = metricsRepository;
        this.configService = configService;
        this.support = support;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public PageResult<AdFindingResponse> listFindings(String userId, String storeId,
                                                       String campaignIdRaw, String statusRaw,
                                                       String anomalyTypeRaw, Integer page,
                                                       Integer pageSize, String sort) {
        support.requireRead(userId, storeId);
        String campaignId = OpsSupport.optionalUuid(campaignIdRaw, "campaign_id");
        String status = OpsSupport.validateEnum(statusRaw, "status", STATUSES, true);
        String anomalyType = OpsSupport.validateEnum(anomalyTypeRaw, "anomaly_type", TYPES, true);
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        String sortValue = OpsSupport.validateSort(sort);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (campaignId == null) {
            for (AdCampaignRow campaign : campaignRepository.listAll(storeId)) {
                refreshCampaign(storeId, campaign, now);
            }
        } else {
            AdCampaignRow campaign = campaignRepository.findById(campaignId).orElse(null);
            if (campaign != null && !storeId.equals(campaign.storeId())) {
                support.crossStore(userId, campaign.storeId(), "campaign_belongs_to_other_store",
                        "/api/ops/ads/anomalies");
            }
            if (campaign != null) {
                refreshCampaign(storeId, campaign, now);
            }
        }
        long total = findingRepository.count(storeId, campaignId, status, anomalyType);
        List<AdFindingResponse> items = findingRepository
                .list(storeId, campaignId, status, anomalyType, sortValue, query.pageSize(),
                        query.offset()).stream()
                .map(this::toResponse)
                .toList();
        return PageResult.of(items, total, query);
    }

    public List<AdFindingResponse> listByCampaign(String storeId, String campaignId) {
        return findingRepository.listByCampaign(storeId, campaignId).stream()
                .map(this::toResponse).toList();
    }

    public void refreshCampaign(String storeId, AdCampaignRow campaign, LocalDateTime now) {
        transactionTemplate.executeWithoutResult(tx -> {
            AdConfig config = configService.load(storeId);
            List<AdMetricRow> metrics = metricsRepository.listByCampaign(storeId, campaign.id());
            List<Detection> detections = detect(storeId, campaign, metrics, config, now);
            for (Detection detection : detections) {
                String activeKey = "AD:" + storeId + ":" + campaign.id() + ":"
                        + detection.anomalyType();
                String evidenceJson = toJson(detection.evidence());
                AdFindingRow existing = findingRepository.findByActiveKey(activeKey).orElse(null);
                if (existing != null && !"CLOSED".equals(existing.status())) {
                    findingRepository.updateExisting(existing.id(), detection.statDate(),
                            detection.severity(), evidenceJson, now);
                } else {
                    String findingId = UuidV7.nextString();
                    findingRepository.insert(findingId, storeId, campaign.id(),
                            detection.anomalyType(), detection.statDate(), detection.severity(),
                            evidenceJson, activeKey, now);
                    Map<String, Object> after = new LinkedHashMap<>();
                    after.put("finding_id", findingId);
                    after.put("campaign_id", campaign.id());
                    after.put("product_id", campaign.productId());
                    after.put("anomaly_type", detection.anomalyType());
                    after.put("stat_date", detection.statDate().toString());
                    after.put("severity", detection.severity());
                    after.put("calculated_at", OpsSupport.instant(now));
                    securityAuditService.recordStore(storeId, "SYSTEM", null,
                            OpsSupport.SOURCE_AD_SCAN, "AD_ANOMALY_FINDING", findingId,
                            "AD_ANOMALY_DETECTED", null, after);
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("finding_id", findingId);
                    payload.put("campaign_id", campaign.id());
                    payload.put("anomaly_type", detection.anomalyType());
                    payload.put("severity", detection.severity());
                    outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                            "ad.anomaly.detected", storeId, "AD_ANOMALY_FINDING", findingId, 1L,
                            payload, null));
                }
            }
        });
    }

    private List<Detection> detect(String storeId, AdCampaignRow campaign, List<AdMetricRow> metrics,
                                   AdConfig config, LocalDateTime now) {
        List<Detection> detections = new ArrayList<>();
        if (metrics == null || metrics.isEmpty()) {
            maybeOutOfStock(storeId, campaign, null, config, now, detections);
            return detections;
        }
        LocalDate latestDate = metrics.get(metrics.size() - 1).statDate();
        AdMetricRow latest = metrics.get(metrics.size() - 1);
        Map<LocalDate, AdMetricRow> byDate = new HashMap<>();
        for (AdMetricRow row : metrics) {
            byDate.put(row.statDate(), row);
        }
        noConversionSpend(campaign, metrics, byDate, latestDate, config, now, detections);
        lowRoas(campaign, byDate, latestDate, config, now, detections);
        ctrDrop(storeId, campaign, metrics, latest, config, now, detections);
        cpcSpike(storeId, campaign, metrics, latest, config, now, detections);
        maybeOutOfStock(storeId, campaign, latestDate, config, now, detections);
        return detections;
    }

    private void noConversionSpend(AdCampaignRow campaign, List<AdMetricRow> metrics,
                                   Map<LocalDate, AdMetricRow> byDate, LocalDate latestDate,
                                   AdConfig config, LocalDateTime now, List<Detection> out) {
        int required = Math.max(1, config.noConversionDays());
        long spend = 0L;
        int count = 0;
        LocalDate cursor = latestDate;
        for (int i = 0; i < required; i++) {
            AdMetricRow row = byDate.get(cursor);
            if (row == null || row.conversions() != 0L) {
                break;
            }
            spend += row.spendCents();
            count++;
            cursor = cursor.minusDays(1);
        }
        if (count < required || spend < config.noConversionSpendCents()) {
            return;
        }
        Map<String, Object> evidence = baseEvidence("NO_CONVERSION_SPEND", campaign, latestDate,
                spend, null, config.noConversionSpendCents(), count, config, now);
        evidence.put("spend_cents", spend);
        evidence.put("conversions", 0L);
        evidence.put("required_days", required);
        evidence.put("days_count", count);
        evidence.put("window_start", latestDate.minusDays(required - 1L).toString());
        evidence.put("threshold_cents", config.noConversionSpendCents());
        out.add(new Detection("NO_CONVERSION_SPEND", latestDate, "HIGH", evidence));
    }

    private void lowRoas(AdCampaignRow campaign, Map<LocalDate, AdMetricRow> byDate,
                         LocalDate latestDate, AdConfig config, LocalDateTime now,
                         List<Detection> out) {
        int required = Math.max(1, config.lowRoasDays());
        BigDecimal effectiveTarget = campaign.targetRoas() != null ? campaign.targetRoas()
                : config.defaultTargetRoas();
        String source = campaign.targetRoas() != null ? "CAMPAIGN" : "STORE_DEFAULT";
        if (effectiveTarget == null || effectiveTarget.signum() <= 0) {
            return;
        }
        List<Double> dailyRoas = new ArrayList<>();
        LocalDate cursor = latestDate;
        for (int i = 0; i < required; i++) {
            AdMetricRow row = byDate.get(cursor);
            if (row == null || row.spendCents() <= 0) {
                return;
            }
            double roas = row.revenueCents() / (double) row.spendCents();
            if (roas >= effectiveTarget.doubleValue()) {
                return;
            }
            dailyRoas.add(roas);
            cursor = cursor.minusDays(1);
        }
        double currentRoas = dailyRoas.get(0);
        Map<String, Object> evidence = baseEvidence("LOW_ROAS", campaign, latestDate, currentRoas,
                effectiveTarget.doubleValue(), effectiveTarget.doubleValue(), required, config, now);
        evidence.put("target_roas", campaign.targetRoas());
        evidence.put("effective_target_roas", effectiveTarget);
        evidence.put("target_source", source);
        evidence.put("days_count", required);
        evidence.put("daily_roas", dailyRoas);
        evidence.put("current_roas", currentRoas);
        out.add(new Detection("LOW_ROAS", latestDate, "HIGH", evidence));
    }

    private void ctrDrop(String storeId, AdCampaignRow campaign, List<AdMetricRow> metrics,
                         AdMetricRow latest, AdConfig config, LocalDateTime now,
                         List<Detection> out) {
        long currentImpressions = latest.impressions();
        if (currentImpressions < config.ctrMinImpressions() || currentImpressions <= 0) {
            return;
        }
        List<AdMetricRow> baselineRows = metricsRepository.listByCampaignBefore(storeId,
                campaign.id(), latest.statDate(), Math.max(1, config.ctrBaselineDays()));
        long baseImpressions = 0L;
        long baseClicks = 0L;
        for (AdMetricRow row : baselineRows) {
            baseImpressions += row.impressions();
            baseClicks += row.clicks();
        }
        if (baseImpressions < config.ctrMinImpressions() || baseImpressions <= 0) {
            return;
        }
        double currentCtr = latest.clicks() / (double) currentImpressions;
        double baselineCtr = baseClicks / (double) baseImpressions;
        if (baselineCtr <= 0) {
            return;
        }
        double drop = (baselineCtr - currentCtr) / baselineCtr;
        double threshold = config.ctrDropRatio().doubleValue();
        if (drop < threshold) {
            return;
        }
        Map<String, Object> evidence = baseEvidence("CTR_DROP", campaign, latest.statDate(),
                currentCtr, baselineCtr, threshold, currentImpressions, config, now);
        evidence.put("current_ctr", currentCtr);
        evidence.put("baseline_ctr", baselineCtr);
        evidence.put("drop_ratio", drop);
        evidence.put("threshold_ratio", threshold);
        evidence.put("current_impressions", currentImpressions);
        evidence.put("current_clicks", latest.clicks());
        evidence.put("baseline_impressions", baseImpressions);
        evidence.put("baseline_clicks", baseClicks);
        evidence.put("baseline_days", config.ctrBaselineDays());
        evidence.put("min_impressions", config.ctrMinImpressions());
        out.add(new Detection("CTR_DROP", latest.statDate(), "MEDIUM", evidence));
    }

    private void cpcSpike(String storeId, AdCampaignRow campaign, List<AdMetricRow> metrics,
                          AdMetricRow latest, AdConfig config, LocalDateTime now,
                          List<Detection> out) {
        long currentClicks = latest.clicks();
        if (currentClicks < config.cpcMinClicks() || currentClicks <= 0) {
            return;
        }
        List<AdMetricRow> baselineRows = metricsRepository.listByCampaignBefore(storeId,
                campaign.id(), latest.statDate(), Math.max(1, config.cpcBaselineDays()));
        long baseClicks = 0L;
        long baseSpend = 0L;
        for (AdMetricRow row : baselineRows) {
            baseClicks += row.clicks();
            baseSpend += row.spendCents();
        }
        if (baseClicks < config.cpcMinClicks() || baseClicks <= 0) {
            return;
        }
        double currentCpc = latest.spendCents() / (double) currentClicks;
        double baselineCpc = baseSpend / (double) baseClicks;
        if (baselineCpc <= 0) {
            return;
        }
        double ratio = config.cpcSpikeRatio().doubleValue();
        if (currentCpc < baselineCpc * ratio) {
            return;
        }
        double actualRatio = currentCpc / baselineCpc;
        Map<String, Object> evidence = baseEvidence("CPC_SPIKE", campaign, latest.statDate(),
                currentCpc, baselineCpc, ratio, currentClicks, config, now);
        evidence.put("current_cpc", currentCpc);
        evidence.put("baseline_cpc", baselineCpc);
        evidence.put("spike_ratio", actualRatio);
        evidence.put("threshold_ratio", ratio);
        evidence.put("current_clicks", currentClicks);
        evidence.put("current_spend_cents", latest.spendCents());
        evidence.put("baseline_clicks", baseClicks);
        evidence.put("baseline_spend_cents", baseSpend);
        evidence.put("baseline_days", config.cpcBaselineDays());
        evidence.put("min_clicks", config.cpcMinClicks());
        out.add(new Detection("CPC_SPIKE", latest.statDate(), "MEDIUM", evidence));
    }

    private void maybeOutOfStock(String storeId, AdCampaignRow campaign, LocalDate latestDate,
                                 AdConfig config, LocalDateTime now, List<Detection> out) {
        if (!"ACTIVE".equals(campaign.status()) && !"PAUSED".equals(campaign.status())) {
            return;
        }
        Long available = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(GREATEST(i.on_hand - i.reserved - i.locked, 0)), 0) "
                        + "FROM product_skus s JOIN inventory i ON i.sku_id = s.id AND i.store_id = s.store_id "
                        + "WHERE s.store_id = ? AND s.product_id = ? AND s.status = 'ACTIVE' "
                        + "AND s.deleted_at IS NULL",
                Long.class, storeId, campaign.productId());
        long availableValue = available == null ? 0L : available;
        if (availableValue > 0) {
            return;
        }
        Long activeSkuCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_skus WHERE store_id = ? AND product_id = ? "
                        + "AND status = 'ACTIVE' AND deleted_at IS NULL",
                Long.class, storeId, campaign.productId());
        LocalDate statDate = latestDate != null ? latestDate : LocalDate.now(ZoneOffset.UTC);
        Map<String, Object> evidence = baseEvidence("OUT_OF_STOCK_AD", campaign, statDate,
                availableValue, null, "available<=0", activeSkuCount == null ? 0L : activeSkuCount,
                config, now);
        evidence.put("available", availableValue);
        evidence.put("product_id", campaign.productId());
        evidence.put("campaign_status", campaign.status());
        evidence.put("active_sku_count", activeSkuCount == null ? 0L : activeSkuCount);
        evidence.put("threshold", "available<=0");
        out.add(new Detection("OUT_OF_STOCK_AD", statDate, "HIGH", evidence));
    }

    private Map<String, Object> baseEvidence(String anomalyType, AdCampaignRow campaign,
                                             LocalDate statDate, Object currentValue,
                                             Object baselineValue, Object threshold,
                                             long sampleSize, AdConfig config,
                                             LocalDateTime now) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("anomaly_type", anomalyType);
        evidence.put("campaign_id", campaign.id());
        evidence.put("product_id", campaign.productId());
        evidence.put("stat_date", statDate.toString());
        evidence.put("current_value", currentValue);
        evidence.put("baseline_value", baselineValue);
        evidence.put("threshold", threshold);
        evidence.put("sample_size", sampleSize);
        evidence.put("calculated_at", OpsSupport.instant(now));
        evidence.put("threshold_version", config.thresholdVersion());
        return evidence;
    }

    private AdFindingResponse toResponse(AdFindingRow row) {
        JsonNode evidence;
        try {
            evidence = row.evidenceJson() == null ? objectMapper.createObjectNode()
                    : objectMapper.readTree(row.evidenceJson());
        } catch (Exception ex) {
            evidence = objectMapper.createObjectNode();
        }
        return new AdFindingResponse(row.id(), row.storeId(), row.campaignId(),
                row.anomalyType(), row.statDate(), row.severity(), evidence, row.status());
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private record Detection(String anomalyType, LocalDate statDate, String severity,
                             Map<String, Object> evidence) {
    }
}
