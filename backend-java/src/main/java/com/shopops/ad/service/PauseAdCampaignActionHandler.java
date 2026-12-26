package com.shopops.ad.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.ad.repository.AdRows.AdCampaignRow;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Map;

/** T15 PAUSE_AD_CAMPAIGN (APPROVAL): ACTIVE -> PAUSED with version CAS. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class PauseAdCampaignActionHandler implements ActionHandler {
    private final AdActionSupport support;

    public PauseAdCampaignActionHandler(AdActionSupport support) {
        this.support = support;
    }

    @Override
    public String actionType() {
        return "PAUSE_AD_CAMPAIGN";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        String campaignId = AdActionSupport.parseCampaignId(ctx.rawParams());
        AdCampaignRow campaign = support.lockOwned(ctx.storeId(), ctx.requesterUserId(),
                campaignId, "/api/ops/actions");
        if (!"ACTIVE".equals(campaign.status())) {
            throw new com.shopops.common.error.ApiException(
                    com.shopops.common.error.ErrorCode.STATE_CONFLICT,
                    "仅 ACTIVE 广告活动可提交暂停审批",
                    Map.of("status", campaign.status()));
        }
        ObjectNode effective = support.mapper().createObjectNode();
        effective.put("campaign_id", campaign.id());
        effective.put("expected_version", campaign.version());
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "暂停广告活动 " + campaign.name();
        return new PreHookResult(effective, campaign.id(), campaign.version(), summary,
                ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        String campaignId = AdActionSupport.parseCampaignId(ctx.params());
        long expected = AdActionSupport.parseExpectedVersion(ctx.params(), true);
        AdCampaignRow campaign = support.lockOwned(ctx.storeId(), ctx.actorUserId(), campaignId,
                "/api/ops/approvals/" + ctx.approvalId() + "/approve");
        if (!"ACTIVE".equals(campaign.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "仅 ACTIVE 广告活动可暂停");
        }
        if (campaign.version() != expected
                || (ctx.expectedBizVersion() != null && campaign.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "广告活动版本已变化");
        }
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        String campaignId = AdActionSupport.parseCampaignId(ctx.params());
        long expected = AdActionSupport.parseExpectedVersion(ctx.params(), true);
        LocalDateTime now = ctx.now();
        AdCampaignRow campaign = support.lockOwned(ctx.storeId(), ctx.actorUserId(), campaignId,
                "/api/ops/actions");
        if (!"ACTIVE".equals(campaign.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "仅 ACTIVE 广告活动可暂停");
        }
        if (campaign.version() != expected
                || (ctx.expectedBizVersion() != null && campaign.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "广告活动版本已变化");
        }
        int updated = support.repository().updateStatus(campaign.id(), campaign.version(),
                "PAUSED", ctx.approvalId(), now);
        if (updated != 1) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "广告活动版本并发冲突");
        }
        support.audit(ctx.storeId(), ctx.actorUserId(), campaign.id(), "AD_CAMPAIGN_PAUSED",
                "ACTIVE", "PAUSED", campaign.budgetCents(), campaign.budgetCents(),
                campaign.version() + 1, now);
        support.emitChanged(ctx.storeId(), campaign.id(), "PAUSED", campaign.budgetCents());
        return new ActionExecutionResult(support.campaignResult(campaign, "PAUSED",
                campaign.budgetCents(), campaign.version() + 1));
    }
}
