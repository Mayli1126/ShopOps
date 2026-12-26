package com.shopops.promotion.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.promotion.repository.PromotionRows.CouponRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

/** T18 RESUME_COUPON (CONFIRMATION): PAUSED -> ACTIVE before use_end_at. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class ResumeCouponActionHandler implements ActionHandler {
    private final PromotionActionSupport as;

    public ResumeCouponActionHandler(PromotionActionSupport as) {
        this.as = as;
    }

    @Override
    public String actionType() {
        return "RESUME_COUPON";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        String couponId = PromotionActionSupport.parseCouponId(ctx.rawParams());
        CouponRow coupon = as.lockCoupon(ctx.storeId(), ctx.requesterUserId(), couponId,
                "/api/ops/actions");
        check(coupon, false);
        ObjectNode effective = as.support().mapper().createObjectNode();
        effective.put("coupon_id", coupon.id());
        effective.put("expected_version", coupon.version());
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "恢复优惠券 " + coupon.name();
        return new PreHookResult(effective, coupon.id(), coupon.version(), summary,
                ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        String couponId = PromotionActionSupport.parseCouponId(ctx.params());
        long expected = PromotionActionSupport.parseExpectedVersion(ctx.params(), true);
        CouponRow coupon = as.lockCoupon(ctx.storeId(), ctx.actorUserId(), couponId,
                "/api/ops/approvals/" + ctx.approvalId() + "/confirm");
        check(coupon, true);
        checkVersion(coupon, expected, ctx.expectedBizVersion(), true);
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        String couponId = PromotionActionSupport.parseCouponId(ctx.params());
        long expected = PromotionActionSupport.parseExpectedVersion(ctx.params(), true);
        CouponRow coupon = as.lockCoupon(ctx.storeId(), ctx.actorUserId(), couponId,
                "/api/ops/actions");
        check(coupon, true);
        checkVersion(coupon, expected, ctx.expectedBizVersion(), true);
        int updated = as.couponRepo().updateStatus(coupon.id(), coupon.version(), "PAUSED",
                "ACTIVE", ctx.approvalId(), ctx.now());
        if (updated != 1) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "优惠券版本并发冲突");
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", "PAUSED");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("coupon_id", coupon.id());
        after.put("status", "ACTIVE");
        after.put("version", coupon.version() + 1);
        as.support().audit(ctx.storeId(), ctx.actorUserId(),
                PromotionSupport.SOURCE_APPROVAL_WORKER, "COUPON", coupon.id(),
                "COUPON_RESUMED", before, after);
        as.support().emitCouponChanged(ctx.storeId(), coupon.id(), "ACTIVE",
                coupon.version() + 1);
        ObjectNode result = as.support().mapper().createObjectNode();
        result.put("coupon_id", coupon.id());
        result.put("status", "ACTIVE");
        result.put("version", coupon.version() + 1);
        return new ActionExecutionResult(result);
    }

    private void check(CouponRow coupon, boolean execution) {
        if ("ENDED".equals(coupon.status()) || !coupon.useEndAt().isAfter(
                LocalDateTime.now(ZoneOffset.UTC))) {
            throw PromotionActionSupport.failure(execution, "COUPON_EXPIRED",
                    "优惠券已过期或已结束");
        }
        if (!"PAUSED".equals(coupon.status())) {
            throw PromotionActionSupport.failure(execution, "STATE_CONFLICT", "仅 PAUSED 优惠券可恢复");
        }
    }

    private void checkVersion(CouponRow coupon, long expected, Long expectedBizVersion,
                              boolean execution) {
        if (coupon.version() != expected
                || (expectedBizVersion != null && coupon.version() != expectedBizVersion)) {
            throw PromotionActionSupport.failure(execution, "VERSION_CONFLICT", "优惠券版本已变化");
        }
    }
}
