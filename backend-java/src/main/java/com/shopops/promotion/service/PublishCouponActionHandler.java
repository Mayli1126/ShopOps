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
import com.shopops.promotion.repository.PromotionRows.CouponRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** T18 PUBLISH_COUPON (APPROVAL): terms snapshot, decision writeback, phase-1 APPROVED->ACTIVE. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class PublishCouponActionHandler implements ActionHandler {
    private final PromotionActionSupport as;

    public PublishCouponActionHandler(PromotionActionSupport as) {
        this.as = as;
    }

    @Override
    public String actionType() {
        return "PUBLISH_COUPON";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        String couponId = PromotionActionSupport.parseCouponId(ctx.rawParams());
        CouponRow coupon = as.lockCoupon(ctx.storeId(), ctx.requesterUserId(), couponId,
                "/api/ops/actions");
        if (!Set.of("DRAFT", "REJECTED").contains(coupon.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "仅 DRAFT/REJECTED 优惠券可提交发布审批",
                    Map.of("status", coupon.status()));
        }
        as.validateCouponTermsForPublish(coupon, false, ctx.now());
        long newVersion = coupon.version() + 1;
        int updated = as.couponRepo().updateStatus(coupon.id(), coupon.version(),
                coupon.status(), "PENDING_REVIEW", ctx.approvalId(), ctx.now());
        if (updated != 1) {
            throw new ApiException(ErrorCode.VERSION_CONFLICT, "优惠券版本并发冲突");
        }
        ObjectNode effective = as.support().mapper().createObjectNode();
        effective.put("coupon_id", coupon.id());
        effective.put("expected_version", newVersion);
        effective.set("terms_snapshot", as.support().couponTermsSnapshot(coupon));
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", coupon.status());
        before.put("version", coupon.version());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("coupon_id", coupon.id());
        after.put("status", "PENDING_REVIEW");
        after.put("version", newVersion);
        after.put("approval_id", ctx.approvalId());
        as.support().audit(ctx.storeId(), ctx.requesterUserId(),
                PromotionSupport.SOURCE_OPS_API, "COUPON", coupon.id(),
                "COUPON_PENDING_REVIEW", before, after);
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "发布优惠券 " + coupon.name();
        return new PreHookResult(effective, coupon.id(), newVersion, summary, ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        String couponId = PromotionActionSupport.parseCouponId(ctx.params());
        long expected = PromotionActionSupport.parseExpectedVersion(ctx.params(), true);
        JsonNode snapshot = PromotionActionSupport.parseTermsSnapshot(ctx.params(), true);
        CouponRow coupon = as.lockCoupon(ctx.storeId(), ctx.actorUserId(), couponId,
                "/api/ops/approvals/" + ctx.approvalId() + "/approve");
        if (!"PENDING_REVIEW".equals(coupon.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "优惠券当前状态不可审批");
        }
        if (coupon.version() != expected
                || (ctx.expectedBizVersion() != null && coupon.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "优惠券版本已变化");
        }
        if (!as.snapshotMatches(snapshot, as.support().couponTermsSnapshot(coupon))) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "优惠券条款已变化");
        }
    }

    @Override
    public void onDecision(ActionDecisionContext ctx) {
        String couponId = PromotionActionSupport.parseCouponId(ctx.params());
        CouponRow coupon = as.lockCoupon(ctx.storeId(), ctx.actorUserId(), couponId,
                "/api/ops/approvals/" + ctx.approvalId() + "/decision");
        String target = switch (ctx.decisionStatus() == null ? "" : ctx.decisionStatus()) {
            case "APPROVED" -> "APPROVED";
            case "REJECTED" -> "REJECTED";
            case "REVISION_REQUESTED", "CANCELLED", "EXPIRED" -> "DRAFT";
            default -> null;
        };
        if (target == null || !"PENDING_REVIEW".equals(coupon.status())) {
            return;
        }
        int updated = as.couponRepo().updateStatus(coupon.id(), coupon.version(),
                "PENDING_REVIEW", target, ctx.approvalId(), ctx.now());
        if (updated != 1) {
            throw new ApiException(ErrorCode.VERSION_CONFLICT, "优惠券版本并发冲突");
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", coupon.status());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("coupon_id", coupon.id());
        after.put("status", target);
        after.put("version", coupon.version() + 1);
        after.put("approval_id", ctx.approvalId());
        as.support().audit(ctx.storeId(), ctx.actorUserId(),
                PromotionSupport.SOURCE_APPROVAL_WORKER, "COUPON", coupon.id(),
                "COUPON_" + target, before, after);
        as.support().emitCouponChanged(ctx.storeId(), coupon.id(), target, coupon.version() + 1);
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        String couponId = PromotionActionSupport.parseCouponId(ctx.params());
        long expected = PromotionActionSupport.parseExpectedVersion(ctx.params(), true);
        JsonNode snapshot = PromotionActionSupport.parseTermsSnapshot(ctx.params(), true);
        CouponRow coupon = as.lockCoupon(ctx.storeId(), ctx.actorUserId(), couponId,
                "/api/ops/actions");
        if (!"APPROVED".equals(coupon.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "优惠券当前状态不可发布");
        }
        if (coupon.version() != expected && coupon.version() != expected + 1) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "优惠券版本已变化");
        }
        if (!as.snapshotMatches(snapshot, as.support().couponTermsSnapshot(coupon))) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "优惠券条款已变化");
        }
        as.validateCouponTermsForPublish(coupon, true, ctx.now());
        int updated = as.couponRepo().updateStatus(coupon.id(), coupon.version(), "APPROVED",
                "ACTIVE", ctx.approvalId(), ctx.now());
        if (updated != 1) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "优惠券版本并发冲突");
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", "APPROVED");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("coupon_id", coupon.id());
        after.put("status", "ACTIVE");
        after.put("version", coupon.version() + 1);
        as.support().audit(ctx.storeId(), ctx.actorUserId(),
                PromotionSupport.SOURCE_APPROVAL_WORKER, "COUPON", coupon.id(),
                "COUPON_PUBLISHED", before, after);
        as.support().emitCouponChanged(ctx.storeId(), coupon.id(), "ACTIVE",
                coupon.version() + 1);
        ObjectNode result = as.support().mapper().createObjectNode();
        result.put("coupon_id", coupon.id());
        result.put("status", "ACTIVE");
        result.put("version", coupon.version() + 1);
        return new ActionExecutionResult(result);
    }

    @Override
    public void onExecutionFailed(ActionExecutionFailedContext ctx) {
        String couponId = PromotionSupport.text(ctx.params(), "coupon_id");
        if (couponId == null || !com.shopops.common.support.OpsSupport.isUuid(couponId)) {
            return;
        }
        CouponRow coupon = as.couponRepo().findByIdForUpdate(couponId).orElse(null);
        if (coupon == null || !ctx.storeId().equals(coupon.storeId())) {
            return;
        }
        if (!"APPROVED".equals(coupon.status()) && !"PENDING_REVIEW".equals(coupon.status())) {
            return;
        }
        int updated = as.couponRepo().updateStatus(coupon.id(), coupon.version(),
                coupon.status(), "DRAFT", null, ctx.now());
        if (updated == 1) {
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", coupon.status());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("coupon_id", coupon.id());
            after.put("status", "DRAFT");
            after.put("reason", "EXECUTION_FAILED");
            as.support().audit(ctx.storeId(), null, PromotionSupport.SOURCE_APPROVAL_WORKER,
                    "COUPON", coupon.id(), "COUPON_EXECUTION_FAILED_DRAFT", before, after);
        }
    }
}
