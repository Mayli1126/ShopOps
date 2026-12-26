package com.shopops.ad.service;

import com.shopops.ad.dto.AdCampaignCreateRequest;
import com.shopops.ad.dto.AdCampaignResponse;
import com.shopops.ad.dto.AdTargetUpdateRequest;
import com.shopops.ad.repository.AdCampaignRepository;
import com.shopops.ad.repository.AdRows.AdCampaignRow;
import com.shopops.ad.service.AdConfigService.AdConfig;
import com.shopops.catalog.repository.CatalogRows.OpsProductRow;
import com.shopops.catalog.repository.OpsProductRepository;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** T15 ad campaign CRUD, target ROAS direct config and manual resume. */
@Service
public class AdCampaignService {
    public static final Set<String> STATUSES = Set.of("DRAFT", "ACTIVE", "PAUSED", "ENDED");
    private static final BigDecimal MAX_ROAS = new BigDecimal("999999.9999");

    private final AdCampaignRepository campaignRepository;
    private final OpsProductRepository productRepository;
    private final AdConfigService configService;
    private final AdMetricsService metricsService;
    private final AdFindingService findingService;
    private final OpsSupport support;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final TransactionTemplate transactionTemplate;

    public AdCampaignService(AdCampaignRepository campaignRepository,
                             OpsProductRepository productRepository,
                             AdConfigService configService,
                             AdMetricsService metricsService,
                             AdFindingService findingService,
                             OpsSupport support,
                             SecurityAuditService securityAuditService,
                             OutboxEventService outboxEventService,
                             PlatformTransactionManager transactionManager) {
        this.campaignRepository = campaignRepository;
        this.productRepository = productRepository;
        this.configService = configService;
        this.metricsService = metricsService;
        this.findingService = findingService;
        this.support = support;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public AdCampaignResponse create(String userId, String storeId, AdCampaignCreateRequest request) {
        support.requireWriteRole(userId, storeId);
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        String productId = OpsSupport.requireUuid(request.productId(), "product_id");
        String name = request.name() == null ? null : request.name().trim();
        if (name == null || name.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "name 不能为空",
                    Map.of("field", "name"));
        }
        if (name.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "name 长度不能超过 128",
                    Map.of("field", "name"));
        }
        if (request.budgetCents() == null || request.budgetCents() < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "budget_cents 必须为非负整数",
                    Map.of("field", "budget_cents"));
        }
        BigDecimal targetRoas = normalizeTargetRoas(request.targetRoas());
        LocalDateTime startAt = OpsSupport.parseDateTime(request.startAt(), "start_at");
        LocalDateTime endAt = request.endAt() == null || request.endAt().isBlank() ? null
                : OpsSupport.parseDateTime(request.endAt(), "end_at");
        if (endAt != null && endAt.isBefore(startAt)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "end_at 不能早于 start_at",
                    Map.of("field", "end_at"));
        }
        OpsProductRow product = productRepository.findProductById(productId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "商品不存在"));
        if (!storeId.equals(product.storeId())) {
            support.crossStore(userId, product.storeId(), "product_belongs_to_other_store",
                    "/api/ops/ad-campaigns");
        }
        if (product.deletedAt() != null || "DELETED".equals(product.status())) {
            throw new ApiException(ErrorCode.NOT_FOUND, "商品不存在");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String id = UuidV7.nextString();
        transactionTemplate.executeWithoutResult(tx -> {
            campaignRepository.insert(id, storeId, productId, name, request.budgetCents(),
                    targetRoas, startAt, endAt, now);
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("campaign_id", id);
            after.put("product_id", productId);
            after.put("name", name);
            after.put("status", "DRAFT");
            after.put("budget_cents", request.budgetCents());
            after.put("target_roas", targetRoas);
            after.put("start_at", OpsSupport.instant(startAt));
            after.put("end_at", OpsSupport.instant(endAt));
            securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                    "AD_CAMPAIGN", id, "AD_CAMPAIGN_CREATED", null, after);
            emitChanged(storeId, id, "DRAFT", request.budgetCents());
        });
        return toResponse(campaignRepository.findById(id).orElseThrow(() ->
                new ApiException(ErrorCode.INTERNAL_ERROR, "广告活动创建失败")));
    }

    public PageResult<AdCampaignResponse> list(String userId, String storeId, String statusRaw,
                                               String productIdRaw, Integer page,
                                               Integer pageSize, String sort) {
        support.requireRead(userId, storeId);
        String status = OpsSupport.validateEnum(statusRaw, "status", STATUSES, true);
        String productId = OpsSupport.optionalUuid(productIdRaw, "product_id");
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        String sortValue = OpsSupport.validateSort(sort);
        long total = campaignRepository.count(storeId, status, productId);
        List<AdCampaignResponse> items = campaignRepository
                .list(storeId, status, productId, sortValue, query.pageSize(), query.offset())
                .stream().map(AdCampaignService::toResponse).toList();
        return PageResult.of(items, total, query);
    }

    public Map<String, Object> detail(String userId, String storeId, String campaignId) {
        support.requireRead(userId, storeId);
        OpsSupport.requireUuidPath(campaignId, "广告活动不存在");
        AdCampaignRow campaign = campaignRepository.findById(campaignId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "广告活动不存在"));
        if (!storeId.equals(campaign.storeId())) {
            support.crossStore(userId, campaign.storeId(), "campaign_belongs_to_other_store",
                    "/api/ops/ad-campaigns/" + campaignId);
        }
        AdConfig config = configService.load(storeId);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        findingService.refreshCampaign(storeId, campaign, now);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", campaign.id());
        result.put("store_id", campaign.storeId());
        result.put("product_id", campaign.productId());
        result.put("name", campaign.name());
        result.put("status", campaign.status());
        result.put("budget_cents", campaign.budgetCents());
        result.put("target_roas", campaign.targetRoas());
        result.put("start_at", campaign.startAt());
        result.put("end_at", campaign.endAt());
        result.put("approval_id", campaign.approvalId());
        result.put("version", campaign.version());
        result.put("metrics_summary", metricsService.summaryForCampaign(storeId, campaignId));
        result.put("anomalies", findingService.listByCampaign(storeId, campaignId));
        result.put("effective_target_roas", effectiveTarget(campaign, config));
        return result;
    }

    public AdCampaignResponse manualResume(String userId, String storeId, String campaignId) {
        support.requireWriteRole(userId, storeId);
        OpsSupport.requireUuidPath(campaignId, "广告活动不存在");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        transactionTemplate.executeWithoutResult(tx -> {
            AdCampaignRow campaign = campaignRepository.findByIdForUpdate(campaignId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "广告活动不存在"));
            if (!storeId.equals(campaign.storeId())) {
                support.crossStore(userId, campaign.storeId(), "campaign_belongs_to_other_store",
                        "/api/ops/ad-campaigns/" + campaignId + "/resume");
            }
            if (!"PAUSED".equals(campaign.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "仅暂停中的广告活动可恢复",
                        Map.of("status", campaign.status()));
            }
            int updated = campaignRepository.updateStatus(campaign.id(), campaign.version(),
                    "ACTIVE", campaign.approvalId(), now);
            if (updated != 1) {
                throw new ApiException(ErrorCode.VERSION_CONFLICT, "广告活动版本并发冲突");
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", "PAUSED");
            before.put("budget_cents", campaign.budgetCents());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("campaign_id", campaign.id());
            after.put("status", "ACTIVE");
            after.put("budget_cents", campaign.budgetCents());
            after.put("version", campaign.version() + 1);
            securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                    "AD_CAMPAIGN", campaign.id(), "AD_CAMPAIGN_RESUMED", before, after);
            emitChanged(storeId, campaign.id(), "ACTIVE", campaign.budgetCents());
        });
        return toResponse(campaignRepository.findById(campaignId).orElseThrow(() ->
                new ApiException(ErrorCode.INTERNAL_ERROR, "广告活动恢复失败")));
    }

    public Map<String, Object> target(String userId, String storeId, String campaignId) {
        support.requireRead(userId, storeId);
        AdCampaignRow campaign = requireOwnedCampaign(userId, storeId, campaignId);
        return targetMap(storeId, campaign);
    }

    public Map<String, Object> updateTarget(String userId, String storeId, String campaignId,
                                            AdTargetUpdateRequest request) {
        support.requireWriteRole(userId, storeId);
        OpsSupport.requireUuidPath(campaignId, "广告活动不存在");
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        BigDecimal targetRoas = normalizeTargetRoas(request.targetRoas());
        if (targetRoas == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "target_roas 不能为空",
                    Map.of("field", "target_roas"));
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        transactionTemplate.executeWithoutResult(tx -> {
            AdCampaignRow campaign = campaignRepository.findByIdForUpdate(campaignId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "广告活动不存在"));
            if (!storeId.equals(campaign.storeId())) {
                support.crossStore(userId, campaign.storeId(), "campaign_belongs_to_other_store",
                        "/api/ops/ad-campaigns/" + campaignId + "/target");
            }
            int updated = campaignRepository.updateTargetRoas(campaign.id(), campaign.version(),
                    targetRoas, now);
            if (updated != 1) {
                throw new ApiException(ErrorCode.VERSION_CONFLICT, "广告活动版本并发冲突");
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("target_roas", campaign.targetRoas());
            before.put("version", campaign.version());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("campaign_id", campaign.id());
            after.put("target_roas", targetRoas);
            after.put("version", campaign.version() + 1);
            securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                    "AD_CAMPAIGN", campaign.id(), "AD_CAMPAIGN_TARGET_ROAS_UPDATED", before, after);
            emitChanged(storeId, campaign.id(), campaign.status(), campaign.budgetCents());
        });
        AdCampaignRow updated = requireOwnedCampaign(userId, storeId, campaignId);
        return targetMap(storeId, updated);
    }

    private AdCampaignRow requireOwnedCampaign(String userId, String storeId, String campaignId) {
        OpsSupport.requireUuidPath(campaignId, "广告活动不存在");
        AdCampaignRow campaign = campaignRepository.findById(campaignId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "广告活动不存在"));
        if (!storeId.equals(campaign.storeId())) {
            support.crossStore(userId, campaign.storeId(), "campaign_belongs_to_other_store",
                    "/api/ops/ad-campaigns/" + campaignId);
        }
        return campaign;
    }

    private Map<String, Object> targetMap(String storeId, AdCampaignRow campaign) {
        AdConfig config = configService.load(storeId);
        boolean configured = campaign.targetRoas() != null;
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("campaign_id", campaign.id());
        map.put("target_roas", campaign.targetRoas());
        map.put("effective_target_roas", configured ? campaign.targetRoas()
                : config.defaultTargetRoas());
        map.put("source", configured ? "CAMPAIGN" : "STORE_DEFAULT");
        map.put("version", campaign.version());
        map.put("updated_at", campaign.updatedAt());
        return map;
    }

    private static BigDecimal effectiveTarget(AdCampaignRow campaign, AdConfig config) {
        return campaign.targetRoas() != null ? campaign.targetRoas() : config.defaultTargetRoas();
    }

    private static BigDecimal normalizeTargetRoas(BigDecimal value) {
        if (value == null) {
            return null;
        }
        if (value.signum() < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "target_roas 必须大于等于 0",
                    Map.of("field", "target_roas"));
        }
        BigDecimal scaled = value.setScale(4, RoundingMode.HALF_UP);
        if (scaled.compareTo(MAX_ROAS) > 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "target_roas 超出范围",
                    Map.of("field", "target_roas"));
        }
        return scaled;
    }

    private void emitChanged(String storeId, String campaignId, String status, long budgetCents) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("campaign_id", campaignId);
        payload.put("status", status);
        payload.put("budget_cents", budgetCents);
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "ad.campaign.changed", storeId, "AD_CAMPAIGN", campaignId, 1L, payload, null));
    }

    public static AdCampaignResponse toResponse(AdCampaignRow row) {
        return new AdCampaignResponse(row.id(), row.storeId(), row.productId(), row.name(),
                row.status(), row.budgetCents(), row.targetRoas(), row.startAt(), row.endAt(),
                row.approvalId(), row.version());
    }
}
