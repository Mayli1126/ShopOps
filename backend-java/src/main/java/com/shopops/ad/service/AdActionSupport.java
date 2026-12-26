package com.shopops.ad.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.ad.repository.AdCampaignRepository;
import com.shopops.ad.repository.AdRows.AdCampaignRow;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.support.OpsSupport;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/** Shared helpers for T15 ad campaign ActionHandlers. */
@Component
public class AdActionSupport {
    private final AdCampaignRepository campaignRepository;
    private final OpsSupport support;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final ObjectMapper objectMapper;

    public AdActionSupport(AdCampaignRepository campaignRepository, OpsSupport support,
                           SecurityAuditService securityAuditService,
                           OutboxEventService outboxEventService, ObjectMapper objectMapper) {
        this.campaignRepository = campaignRepository;
        this.support = support;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.objectMapper = objectMapper;
    }

    public AdCampaignRepository repository() {
        return campaignRepository;
    }

    public ObjectMapper mapper() {
        return objectMapper;
    }

    public AdCampaignRow lockOwned(String storeId, String actorId, String campaignId,
                                   String path) {
        if (!OpsSupport.isUuid(campaignId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "广告活动不存在");
        }
        AdCampaignRow campaign = campaignRepository.findByIdForUpdate(campaignId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "广告活动不存在"));
        if (!storeId.equals(campaign.storeId())) {
            support.crossStore(actorId, campaign.storeId(), "campaign_belongs_to_other_store",
                    path);
        }
        return campaign;
    }

    public static String parseCampaignId(JsonNode params) {
        JsonNode node = params == null ? null : params.get("campaign_id");
        if (node == null || !node.isTextual() || !OpsSupport.isUuid(node.asText())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "campaign_id 必须为 UUID",
                    Map.of("field", "campaign_id"));
        }
        return node.asText();
    }

    public static long parseExpectedVersion(JsonNode params, boolean execution) {
        JsonNode node = params == null ? null : params.get("expected_version");
        if (node == null || !node.isIntegralNumber() || node.asLong() < 0) {
            if (execution) {
                throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false,
                        "广告活动版本参数非法");
            }
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "expected_version 非法",
                    Map.of("field", "expected_version"));
        }
        return node.asLong();
    }

    public void audit(String storeId, String actorId, String campaignId, String action,
                      String beforeStatus, String afterStatus, Long budgetBefore, Long budgetAfter,
                      Long version, LocalDateTime now) {
        Map<String, Object> before = new LinkedHashMap<>();
        if (beforeStatus != null) {
            before.put("status", beforeStatus);
        }
        if (budgetBefore != null) {
            before.put("budget_cents", budgetBefore);
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("campaign_id", campaignId);
        if (afterStatus != null) {
            after.put("status", afterStatus);
        }
        if (budgetAfter != null) {
            after.put("budget_cents", budgetAfter);
        }
        if (version != null) {
            after.put("version", version);
        }
        after.put("changed_at", OpsSupport.instant(now));
        securityAuditService.recordStore(storeId, "USER", actorId,
                OpsSupport.SOURCE_APPROVAL_WORKER, "AD_CAMPAIGN", campaignId, action,
                before.isEmpty() ? null : before, after);
    }

    public void emitChanged(String storeId, String campaignId, String status, long budgetCents) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("campaign_id", campaignId);
        payload.put("status", status);
        payload.put("budget_cents", budgetCents);
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "ad.campaign.changed", storeId, "AD_CAMPAIGN", campaignId, 1L, payload, null));
    }

    public ObjectNode campaignResult(AdCampaignRow campaign, String status, long budgetCents,
                                     long version) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("campaign_id", campaign.id());
        result.put("status", status);
        result.put("budget_cents", budgetCents);
        result.put("version", version);
        return result;
    }
}
