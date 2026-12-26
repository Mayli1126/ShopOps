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
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;

/** T15 UPDATE_AD_CAMPAIGN_BUDGET (APPROVAL): ACTIVE/PAUSED budget change without status change. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class UpdateAdCampaignBudgetActionHandler implements ActionHandler {
    private static final Set<String> BUDGET_STATES = Set.of("ACTIVE", "PAUSED");

    private final AdActionSupport support;

    public UpdateAdCampaignBudgetActionHandler(AdActionSupport support) {
        this.support = support;
    }

    @Override
    public String actionType() {
        return "UPDATE_AD_CAMPAIGN_BUDGET";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        String campaignId = AdActionSupport.parseCampaignId(ctx.rawParams());
        long newBudget = parseNewBudget(ctx.rawParams(), false);
        AdCampaignRow campaign = support.lockOwned(ctx.storeId(), ctx.requesterUserId(),
                campaignId, "/api/ops/actions");
        if (!BUDGET_STATES.contains(campaign.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "仅 ACTIVE/PAUSED 广告活动可调整预算",
                    Map.of("status", campaign.status()));
        }
        ObjectNode effective = support.mapper().createObjectNode();
        effective.put("campaign_id", campaign.id());
        effective.put("new_budget_cents", newBudget);
        effective.put("expected_version", campaign.version());
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "调整广告预算 " + campaign.name();
        return new PreHookResult(effective, campaign.id(), campaign.version(), summary,
                ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        String campaignId = AdActionSupport.parseCampaignId(ctx.params());
        long newBudget = parseNewBudget(ctx.params(), true);
        long expected = AdActionSupport.parseExpectedVersion(ctx.params(), true);
        AdCampaignRow campaign = support.lockOwned(ctx.storeId(), ctx.actorUserId(), campaignId,
                "/api/ops/approvals/" + ctx.approvalId() + "/approve");
        if (!BUDGET_STATES.contains(campaign.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false,
                    "仅 ACTIVE/PAUSED 广告活动可调整预算");
        }
        if (campaign.version() != expected
                || (ctx.expectedBizVersion() != null && campaign.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "广告活动版本已变化");
        }
        if (newBudget < 0) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "预算不能为负");
        }
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        String campaignId = AdActionSupport.parseCampaignId(ctx.params());
        long newBudget = parseNewBudget(ctx.params(), true);
        long expected = AdActionSupport.parseExpectedVersion(ctx.params(), true);
        LocalDateTime now = ctx.now();
        AdCampaignRow campaign = support.lockOwned(ctx.storeId(), ctx.actorUserId(), campaignId,
                "/api/ops/actions");
        if (!BUDGET_STATES.contains(campaign.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false,
                    "仅 ACTIVE/PAUSED 广告活动可调整预算");
        }
        if (campaign.version() != expected
                || (ctx.expectedBizVersion() != null && campaign.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "广告活动版本已变化");
        }
        if (newBudget < 0) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "预算不能为负");
        }
        int updated = support.repository().updateBudget(campaign.id(), campaign.version(),
                newBudget, ctx.approvalId(), now);
        if (updated != 1) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "广告活动版本并发冲突");
        }
        support.audit(ctx.storeId(), ctx.actorUserId(), campaign.id(),
                "AD_CAMPAIGN_BUDGET_UPDATED", campaign.status(), campaign.status(),
                campaign.budgetCents(), newBudget, campaign.version() + 1, now);
        support.emitChanged(ctx.storeId(), campaign.id(), campaign.status(), newBudget);
        return new ActionExecutionResult(support.campaignResult(campaign, campaign.status(),
                newBudget, campaign.version() + 1));
    }

    private static long parseNewBudget(JsonNode params, boolean execution) {
        JsonNode node = params == null ? null : params.get("new_budget_cents");
        if (node == null || !node.isIntegralNumber() || node.asLong() < 0) {
            if (execution) {
                throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false,
                        "预算参数非法");
            }
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "new_budget_cents 必须为非负整数",
                    Map.of("field", "new_budget_cents"));
        }
        return node.asLong();
    }
}
