package com.shopops.promotion.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.promotion.repository.PromotionRows.FlashActivityRow;
import com.shopops.promotion.repository.PromotionRows.FlashItemRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** T18 INCREASE_FLASH_SALE_STOCK (APPROVAL): only SCHEDULED before start_at, lock extra stock. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class IncreaseFlashSaleStockActionHandler implements ActionHandler {
    private final PromotionActionSupport as;

    public IncreaseFlashSaleStockActionHandler(PromotionActionSupport as) {
        this.as = as;
    }

    @Override
    public String actionType() {
        return "INCREASE_FLASH_SALE_STOCK";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        String activityId = PromotionActionSupport.parseActivityId(ctx.rawParams());
        FlashActivityRow activity = as.lockFlash(ctx.storeId(), ctx.requesterUserId(), activityId,
                "/api/ops/actions");
        checkState(activity, ctx.now(), false);
        List<PromotionActionSupport.IncreaseItem> increaseItems =
                PromotionActionSupport.parseIncreaseItems(ctx.rawParams(), false);
        Map<String, FlashItemRow> byId = itemMap(activityId);
        for (PromotionActionSupport.IncreaseItem item : increaseItems) {
            if (!byId.containsKey(item.activityItemId())) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "活动商品不属于该活动",
                        Map.of("field", "items.activity_item_id"));
            }
        }
        ObjectNode effective = as.support().mapper().createObjectNode();
        effective.put("activity_id", activity.id());
        ArrayNode array = effective.putArray("items");
        for (PromotionActionSupport.IncreaseItem item : increaseItems) {
            ObjectNode node = array.addObject();
            node.put("activity_item_id", item.activityItemId());
            node.put("delta", item.delta());
        }
        effective.put("expected_version", activity.version());
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "秒杀活动加库存 " + activity.name();
        return new PreHookResult(effective, activity.id(), activity.version(), summary,
                ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        String activityId = PromotionActionSupport.parseActivityId(ctx.params());
        long expected = PromotionActionSupport.parseExpectedVersion(ctx.params(), true);
        List<PromotionActionSupport.IncreaseItem> items =
                PromotionActionSupport.parseIncreaseItems(ctx.params(), true);
        FlashActivityRow activity = as.lockFlash(ctx.storeId(), ctx.actorUserId(), activityId,
                "/api/ops/approvals/" + ctx.approvalId() + "/approve");
        checkState(activity, ctx.now(), true);
        if (activity.version() != expected
                || (ctx.expectedBizVersion() != null && activity.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "秒杀活动版本已变化");
        }
        Map<String, FlashItemRow> byId = itemMap(activityId);
        for (PromotionActionSupport.IncreaseItem item : items) {
            if (!byId.containsKey(item.activityItemId())) {
                throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false,
                        "活动商品不属于该活动");
            }
        }
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        String activityId = PromotionActionSupport.parseActivityId(ctx.params());
        long expected = PromotionActionSupport.parseExpectedVersion(ctx.params(), true);
        List<PromotionActionSupport.IncreaseItem> items =
                PromotionActionSupport.parseIncreaseItems(ctx.params(), true);
        LocalDateTime now = ctx.now();
        FlashActivityRow activity = as.lockFlash(ctx.storeId(), ctx.actorUserId(), activityId,
                "/api/ops/actions");
        checkState(activity, now, true);
        if (activity.version() != expected
                || (ctx.expectedBizVersion() != null && activity.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "秒杀活动版本已变化");
        }
        long totalDelta = 0L;
        for (PromotionActionSupport.IncreaseItem requestItem : items) {
            FlashItemRow item = as.flashRepo().findItemByIdForUpdate(requestItem.activityItemId())
                    .orElse(null);
            if (item == null || !activityId.equals(item.activityId())) {
                throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false,
                        "活动商品不属于该活动");
            }
            if (!as.support().tryLockInventory(ctx.storeId(), item.skuId(), requestItem.delta(),
                    activityId, ctx.actorUserId(), PromotionSupport.SOURCE_APPROVAL_WORKER, now)) {
                throw new ActionExecutionException("INVENTORY_INSUFFICIENT", false,
                        "可用库存不足，无法增加活动库存");
            }
            int updated = as.flashRepo().increaseItemStock(item.id(), item.version(),
                    requestItem.delta(), now);
            if (updated != 1) {
                throw new ActionExecutionException("VERSION_CONFLICT", false, "活动商品版本并发冲突");
            }
            totalDelta += requestItem.delta();
        }
        int bumped = as.flashRepo().bumpActivityVersion(activity.id(), activity.version(), now);
        if (bumped != 1) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "秒杀活动版本并发冲突");
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("version", activity.version());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("activity_id", activity.id());
        after.put("status", activity.status());
        after.put("added_stock", totalDelta);
        after.put("version", activity.version() + 1);
        as.support().audit(ctx.storeId(), ctx.actorUserId(),
                PromotionSupport.SOURCE_APPROVAL_WORKER, "FLASH_SALE_ACTIVITY", activity.id(),
                "FLASH_SALE_STOCK_INCREASED", before, after);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("activity_id", activity.id());
        payload.put("status", activity.status());
        as.support().emit("flash_sale.activity.changed", ctx.storeId(), "FLASH_SALE_ACTIVITY",
                activity.id(), activity.version() + 1, payload);
        ObjectNode result = as.support().mapper().createObjectNode();
        result.put("activity_id", activity.id());
        result.put("status", activity.status());
        result.put("added_stock", totalDelta);
        result.put("version", activity.version() + 1);
        return new ActionExecutionResult(result);
    }

    private void checkState(FlashActivityRow activity, LocalDateTime now, boolean execution) {
        if ("ENDED".equals(activity.status()) || !activity.endAt().isAfter(now)) {
            throw PromotionActionSupport.failure(execution, "ACTIVITY_ENDED",
                    "秒杀活动已结束，不能增加库存");
        }
        if (!"SCHEDULED".equals(activity.status()) || !activity.startAt().isAfter(now)) {
            throw PromotionActionSupport.failure(execution, "STATE_CONFLICT",
                    "仅 SCHEDULED 且开始前可增加库存");
        }
    }

    private Map<String, FlashItemRow> itemMap(String activityId) {
        Map<String, FlashItemRow> map = new LinkedHashMap<>();
        for (FlashItemRow item : as.flashRepo().listItems(activityId)) {
            map.put(item.id(), item);
        }
        return map;
    }
}
