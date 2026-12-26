package com.shopops.promotion.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.promotion.repository.PromotionRows.FlashActivityRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/** T18 PAUSE_FLASH_SALE (CONFIRMATION): ACTIVE -> PAUSED. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class PauseFlashSaleActionHandler implements ActionHandler {
    private final PromotionActionSupport as;

    public PauseFlashSaleActionHandler(PromotionActionSupport as) {
        this.as = as;
    }

    @Override
    public String actionType() {
        return "PAUSE_FLASH_SALE";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        String activityId = PromotionActionSupport.parseActivityId(ctx.rawParams());
        FlashActivityRow activity = as.lockFlash(ctx.storeId(), ctx.requesterUserId(), activityId,
                "/api/ops/actions");
        if ("ENDED".equals(activity.status())) {
            throw PromotionActionSupport.failure(false, "ACTIVITY_ENDED", "秒杀活动已结束");
        }
        if (!"ACTIVE".equals(activity.status())) {
            throw PromotionActionSupport.failure(false, "STATE_CONFLICT", "仅 ACTIVE 活动可暂停");
        }
        ObjectNode effective = as.support().mapper().createObjectNode();
        effective.put("activity_id", activity.id());
        effective.put("expected_version", activity.version());
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "暂停秒杀活动 " + activity.name();
        return new PreHookResult(effective, activity.id(), activity.version(), summary,
                ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        String activityId = PromotionActionSupport.parseActivityId(ctx.params());
        long expected = PromotionActionSupport.parseExpectedVersion(ctx.params(), true);
        FlashActivityRow activity = as.lockFlash(ctx.storeId(), ctx.actorUserId(), activityId,
                "/api/ops/approvals/" + ctx.approvalId() + "/confirm");
        check(activity, expected, ctx.expectedBizVersion(), true);
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        String activityId = PromotionActionSupport.parseActivityId(ctx.params());
        long expected = PromotionActionSupport.parseExpectedVersion(ctx.params(), true);
        FlashActivityRow activity = as.lockFlash(ctx.storeId(), ctx.actorUserId(), activityId,
                "/api/ops/actions");
        check(activity, expected, ctx.expectedBizVersion(), true);
        int updated = as.flashRepo().updateActivityStatus(activity.id(), activity.version(),
                "ACTIVE", "PAUSED", ctx.approvalId(), ctx.now());
        if (updated != 1) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "秒杀活动版本并发冲突");
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", "ACTIVE");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("activity_id", activity.id());
        after.put("status", "PAUSED");
        after.put("version", activity.version() + 1);
        as.support().audit(ctx.storeId(), ctx.actorUserId(),
                PromotionSupport.SOURCE_APPROVAL_WORKER, "FLASH_SALE_ACTIVITY", activity.id(),
                "FLASH_SALE_PAUSED", before, after);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("activity_id", activity.id());
        payload.put("status", "PAUSED");
        as.support().emit("flash_sale.activity.changed", ctx.storeId(), "FLASH_SALE_ACTIVITY",
                activity.id(), activity.version() + 1, payload);
        ObjectNode result = as.support().mapper().createObjectNode();
        result.put("activity_id", activity.id());
        result.put("status", "PAUSED");
        result.put("version", activity.version() + 1);
        return new ActionExecutionResult(result);
    }

    private void check(FlashActivityRow activity, long expected, Long expectedBizVersion,
                       boolean execution) {
        if ("ENDED".equals(activity.status())) {
            throw PromotionActionSupport.failure(execution, "ACTIVITY_ENDED", "秒杀活动已结束");
        }
        if (!"ACTIVE".equals(activity.status())) {
            throw PromotionActionSupport.failure(execution, "STATE_CONFLICT", "仅 ACTIVE 活动可暂停");
        }
        if (activity.version() != expected
                || (expectedBizVersion != null && activity.version() != expectedBizVersion)) {
            throw PromotionActionSupport.failure(execution, "VERSION_CONFLICT", "秒杀活动版本已变化");
        }
    }
}
