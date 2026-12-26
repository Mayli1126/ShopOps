package com.shopops.promotion.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.promotion.repository.PromotionRows.FlashActivityRow;
import com.shopops.promotion.repository.PromotionRows.FlashItemRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** T18 END_FLASH_SALE (CONFIRMATION): SCHEDULED/ACTIVE/PAUSED -> ENDED, release unallocated locked stock. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class EndFlashSaleActionHandler implements ActionHandler {
    private final PromotionActionSupport as;

    public EndFlashSaleActionHandler(PromotionActionSupport as) {
        this.as = as;
    }

    @Override
    public String actionType() {
        return "END_FLASH_SALE";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        String activityId = PromotionActionSupport.parseActivityId(ctx.rawParams());
        FlashActivityRow activity = as.lockFlash(ctx.storeId(), ctx.requesterUserId(), activityId,
                "/api/ops/actions");
        check(activity, false);
        ObjectNode effective = as.support().mapper().createObjectNode();
        effective.put("activity_id", activity.id());
        effective.put("expected_version", activity.version());
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "结束秒杀活动 " + activity.name();
        return new PreHookResult(effective, activity.id(), activity.version(), summary,
                ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        String activityId = PromotionActionSupport.parseActivityId(ctx.params());
        long expected = PromotionActionSupport.parseExpectedVersion(ctx.params(), true);
        FlashActivityRow activity = as.lockFlash(ctx.storeId(), ctx.actorUserId(), activityId,
                "/api/ops/approvals/" + ctx.approvalId() + "/confirm");
        check(activity, true);
        if (activity.version() != expected
                || (ctx.expectedBizVersion() != null && activity.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "秒杀活动版本已变化");
        }
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        String activityId = PromotionActionSupport.parseActivityId(ctx.params());
        long expected = PromotionActionSupport.parseExpectedVersion(ctx.params(), true);
        LocalDateTime now = ctx.now();
        FlashActivityRow activity = as.lockFlash(ctx.storeId(), ctx.actorUserId(), activityId,
                "/api/ops/actions");
        check(activity, true);
        if (activity.version() != expected
                || (ctx.expectedBizVersion() != null && activity.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "秒杀活动版本已变化");
        }
        long released = 0L;
        List<FlashItemRow> items = as.flashRepo().listItems(activity.id());
        for (FlashItemRow item : items) {
            if (item.remainingStock() > 0) {
                if (!as.support().tryUnlockInventory(ctx.storeId(), item.skuId(),
                        item.remainingStock(), activity.id(), ctx.actorUserId(),
                        PromotionSupport.SOURCE_APPROVAL_WORKER, now)) {
                    throw new ActionExecutionException("STATE_CONFLICT", false, "秒杀锁定库存不一致");
                }
                int zeroed = as.flashRepo().zeroRemainingStock(item.id(), item.remainingStock(),
                        now);
                if (zeroed != 1) {
                    throw new ActionExecutionException("VERSION_CONFLICT", false,
                            "活动商品库存版本并发冲突");
                }
                released += item.remainingStock();
            }
        }
        int updated = as.flashRepo().updateActivityStatus(activity.id(), activity.version(),
                activity.status(), "ENDED", ctx.approvalId(), now);
        if (updated != 1) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "秒杀活动版本并发冲突");
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", activity.status());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("activity_id", activity.id());
        after.put("status", "ENDED");
        after.put("released_stock", released);
        after.put("version", activity.version() + 1);
        as.support().audit(ctx.storeId(), ctx.actorUserId(),
                PromotionSupport.SOURCE_APPROVAL_WORKER, "FLASH_SALE_ACTIVITY", activity.id(),
                "FLASH_SALE_ENDED", before, after);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("activity_id", activity.id());
        payload.put("status", "ENDED");
        as.support().emit("flash_sale.activity.changed", ctx.storeId(), "FLASH_SALE_ACTIVITY",
                activity.id(), activity.version() + 1, payload);
        ObjectNode result = as.support().mapper().createObjectNode();
        result.put("activity_id", activity.id());
        result.put("status", "ENDED");
        result.put("released_stock", released);
        result.put("version", activity.version() + 1);
        return new ActionExecutionResult(result);
    }

    private void check(FlashActivityRow activity, boolean execution) {
        if ("ENDED".equals(activity.status())) {
            throw PromotionActionSupport.failure(execution, "ACTIVITY_ENDED", "秒杀活动已结束");
        }
        if (!Set.of("SCHEDULED", "ACTIVE", "PAUSED").contains(activity.status())) {
            throw PromotionActionSupport.failure(execution, "STATE_CONFLICT", "当前活动状态不可结束");
        }
    }
}
