package com.shopops.promotion.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionFailedContext;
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

/** T18 PUBLISH_FLASH_SALE (APPROVAL): terms snapshot, decision writeback, phase-1 inventory lock. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class PublishFlashSaleActionHandler implements ActionHandler {
    private final PromotionActionSupport as;

    public PublishFlashSaleActionHandler(PromotionActionSupport as) {
        this.as = as;
    }

    @Override
    public String actionType() {
        return "PUBLISH_FLASH_SALE";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        String activityId = PromotionActionSupport.parseActivityId(ctx.rawParams());
        FlashActivityRow activity = as.lockFlash(ctx.storeId(), ctx.requesterUserId(), activityId,
                "/api/ops/actions");
        if (!Set.of("DRAFT", "REJECTED").contains(activity.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "仅 DRAFT/REJECTED 活动可提交发布审批",
                    Map.of("status", activity.status()));
        }
        List<FlashItemRow> items = as.flashRepo().listItems(activity.id());
        as.validateFlashTermsForPublish(activity, items, false, ctx.now());
        long newVersion = activity.version() + 1;
        int updated = as.flashRepo().updateActivityStatus(activity.id(), activity.version(),
                activity.status(), "PENDING_REVIEW", ctx.approvalId(), ctx.now());
        if (updated != 1) {
            throw new ApiException(ErrorCode.VERSION_CONFLICT, "秒杀活动版本并发冲突");
        }
        ObjectNode effective = as.support().mapper().createObjectNode();
        effective.put("activity_id", activity.id());
        effective.put("expected_version", newVersion);
        effective.set("terms_snapshot", as.support().flashTermsSnapshot(activity, items));
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", activity.status());
        before.put("version", activity.version());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("activity_id", activity.id());
        after.put("status", "PENDING_REVIEW");
        after.put("version", newVersion);
        after.put("approval_id", ctx.approvalId());
        as.support().audit(ctx.storeId(), ctx.requesterUserId(),
                PromotionSupport.SOURCE_OPS_API, "FLASH_SALE_ACTIVITY", activity.id(),
                "FLASH_SALE_PENDING_REVIEW", before, after);
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "发布秒杀活动 " + activity.name();
        return new PreHookResult(effective, activity.id(), newVersion, summary, ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        String activityId = PromotionActionSupport.parseActivityId(ctx.params());
        long expected = PromotionActionSupport.parseExpectedVersion(ctx.params(), true);
        JsonNode snapshot = PromotionActionSupport.parseTermsSnapshot(ctx.params(), true);
        FlashActivityRow activity = as.lockFlash(ctx.storeId(), ctx.actorUserId(), activityId,
                "/api/ops/approvals/" + ctx.approvalId() + "/approve");
        if (!"PENDING_REVIEW".equals(activity.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "秒杀活动当前状态不可审批");
        }
        if (activity.version() != expected
                || (ctx.expectedBizVersion() != null && activity.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "秒杀活动版本已变化");
        }
        List<FlashItemRow> items = as.flashRepo().listItems(activityId);
        if (!as.snapshotMatches(snapshot, as.support().flashTermsSnapshot(activity, items))) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "活动条款已变化");
        }
    }

    @Override
    public void onDecision(ActionDecisionContext ctx) {
        String activityId = PromotionActionSupport.parseActivityId(ctx.params());
        FlashActivityRow activity = as.lockFlash(ctx.storeId(), ctx.actorUserId(), activityId,
                "/api/ops/approvals/" + ctx.approvalId() + "/decision");
        String target = switch (ctx.decisionStatus() == null ? "" : ctx.decisionStatus()) {
            case "APPROVED" -> "APPROVED";
            case "REJECTED" -> "REJECTED";
            case "REVISION_REQUESTED", "CANCELLED", "EXPIRED" -> "DRAFT";
            default -> null;
        };
        if (target == null || !"PENDING_REVIEW".equals(activity.status())) {
            return;
        }
        int updated = as.flashRepo().updateActivityStatus(activity.id(), activity.version(),
                "PENDING_REVIEW", target, ctx.approvalId(), ctx.now());
        if (updated != 1) {
            throw new ApiException(ErrorCode.VERSION_CONFLICT, "秒杀活动版本并发冲突");
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", activity.status());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("activity_id", activity.id());
        after.put("status", target);
        after.put("version", activity.version() + 1);
        after.put("approval_id", ctx.approvalId());
        as.support().audit(ctx.storeId(), ctx.actorUserId(),
                PromotionSupport.SOURCE_APPROVAL_WORKER, "FLASH_SALE_ACTIVITY", activity.id(),
                "FLASH_SALE_" + target, before, after);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("activity_id", activity.id());
        payload.put("status", target);
        as.support().emit("flash_sale.activity.changed", ctx.storeId(), "FLASH_SALE_ACTIVITY",
                activity.id(), activity.version() + 1, payload);
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        String activityId = PromotionActionSupport.parseActivityId(ctx.params());
        long expected = PromotionActionSupport.parseExpectedVersion(ctx.params(), true);
        JsonNode snapshot = PromotionActionSupport.parseTermsSnapshot(ctx.params(), true);
        LocalDateTime now = ctx.now();
        FlashActivityRow activity = as.lockFlash(ctx.storeId(), ctx.actorUserId(), activityId,
                "/api/ops/actions");
        if (!"APPROVED".equals(activity.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "秒杀活动当前状态不可发布");
        }
        if (activity.version() != expected && activity.version() != expected + 1) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "秒杀活动版本已变化");
        }
        List<FlashItemRow> items = as.flashRepo().listItems(activityId);
        if (!as.snapshotMatches(snapshot, as.support().flashTermsSnapshot(activity, items))) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "活动条款已变化");
        }
        as.validateFlashTermsForPublish(activity, items, true, now);
        long lockedTotal = 0L;
        for (FlashItemRow item : items) {
            if (!as.support().tryLockInventory(ctx.storeId(), item.skuId(), item.activityStock(),
                    activityId, ctx.actorUserId(), PromotionSupport.SOURCE_APPROVAL_WORKER, now)) {
                throw new ActionExecutionException("INVENTORY_INSUFFICIENT", false,
                        "可用库存不足，无法锁定活动库存");
            }
            lockedTotal += item.activityStock();
        }
        int updated = as.flashRepo().updateActivityStatus(activity.id(), activity.version(),
                "APPROVED", "SCHEDULED", ctx.approvalId(), now);
        if (updated != 1) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "秒杀活动版本并发冲突");
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", activity.status());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("activity_id", activity.id());
        after.put("status", "SCHEDULED");
        after.put("version", activity.version() + 1);
        after.put("locked_stock", lockedTotal);
        as.support().audit(ctx.storeId(), ctx.actorUserId(),
                PromotionSupport.SOURCE_APPROVAL_WORKER, "FLASH_SALE_ACTIVITY", activity.id(),
                "FLASH_SALE_PUBLISHED", before, after);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("activity_id", activity.id());
        payload.put("status", "SCHEDULED");
        as.support().emit("flash_sale.activity.changed", ctx.storeId(), "FLASH_SALE_ACTIVITY",
                activity.id(), activity.version() + 1, payload);
        ObjectNode result = as.support().mapper().createObjectNode();
        result.put("activity_id", activity.id());
        result.put("status", "SCHEDULED");
        result.put("version", activity.version() + 1);
        result.put("locked_stock", lockedTotal);
        return new ActionExecutionResult(result);
    }

    @Override
    public void onExecutionFailed(ActionExecutionFailedContext ctx) {
        String activityId = text(ctx.params(), "activity_id");
        if (activityId == null || !com.shopops.common.support.OpsSupport.isUuid(activityId)) {
            return;
        }
        FlashActivityRow activity = as.flashRepo().findActivityByIdForUpdate(activityId)
                .orElse(null);
        if (activity == null || !ctx.storeId().equals(activity.storeId())) {
            return;
        }
        if (!"APPROVED".equals(activity.status())
                && !"PENDING_REVIEW".equals(activity.status())) {
            return;
        }
        int updated = as.flashRepo().updateActivityStatus(activity.id(), activity.version(),
                activity.status(), "DRAFT", null, ctx.now());
        if (updated == 1) {
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", activity.status());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("activity_id", activity.id());
            after.put("status", "DRAFT");
            after.put("reason", "EXECUTION_FAILED");
            as.support().audit(ctx.storeId(), null, PromotionSupport.SOURCE_APPROVAL_WORKER,
                    "FLASH_SALE_ACTIVITY", activity.id(), "FLASH_SALE_EXECUTION_FAILED_DRAFT",
                    before, after);
        }
    }

    private static String text(JsonNode node, String field) {
        return PromotionSupport.text(node, field);
    }
}
