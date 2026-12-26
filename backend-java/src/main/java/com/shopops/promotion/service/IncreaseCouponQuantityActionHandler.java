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
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.promotion.repository.PromotionRows.CouponRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** T18 INCREASE_COUPON_QUANTITY (APPROVAL): ACTIVE/PAUSED, only total_quantity increases. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class IncreaseCouponQuantityActionHandler implements ActionHandler {
    private final PromotionActionSupport as;

    public IncreaseCouponQuantityActionHandler(PromotionActionSupport as) {
        this.as = as;
    }

    @Override
    public String actionType() {
        return "INCREASE_COUPON_QUANTITY";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        String couponId = PromotionActionSupport.parseCouponId(ctx.rawParams());
        int delta = parseDelta(ctx.rawParams(), false);
        CouponRow coupon = as.lockCoupon(ctx.storeId(), ctx.requesterUserId(), couponId,
                "/api/ops/actions");
        checkStatus(coupon, false);
        ObjectNode effective = as.support().mapper().createObjectNode();
        effective.put("coupon_id", coupon.id());
        effective.put("delta", delta);
        effective.put("expected_version", coupon.version());
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "优惠券增发发行量 " + coupon.name();
        return new PreHookResult(effective, coupon.id(), coupon.version(), summary,
                ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        String couponId = PromotionActionSupport.parseCouponId(ctx.params());
        long expected = PromotionActionSupport.parseExpectedVersion(ctx.params(), true);
        int delta = parseDelta(ctx.params(), true);
        CouponRow coupon = as.lockCoupon(ctx.storeId(), ctx.actorUserId(), couponId,
                "/api/ops/approvals/" + ctx.approvalId() + "/approve");
        checkStatus(coupon, true);
        if (coupon.version() != expected
                || (ctx.expectedBizVersion() != null && coupon.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "优惠券版本已变化");
        }
        checkQuantity(coupon, delta, true);
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        String couponId = PromotionActionSupport.parseCouponId(ctx.params());
        long expected = PromotionActionSupport.parseExpectedVersion(ctx.params(), true);
        int delta = parseDelta(ctx.params(), true);
        CouponRow coupon = as.lockCoupon(ctx.storeId(), ctx.actorUserId(), couponId,
                "/api/ops/actions");
        checkStatus(coupon, true);
        if (coupon.version() != expected
                || (ctx.expectedBizVersion() != null && coupon.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "优惠券版本已变化");
        }
        checkQuantity(coupon, delta, true);
        int newTotal = Math.addExact(coupon.totalQuantity(), delta);
        int updated = as.couponRepo().incrementTotalQuantity(coupon.id(), coupon.version(),
                coupon.totalQuantity(), delta, ctx.now());
        if (updated != 1) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "优惠券发行量并发冲突");
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("total_quantity", coupon.totalQuantity());
        before.put("version", coupon.version());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("coupon_id", coupon.id());
        after.put("total_quantity", newTotal);
        after.put("delta", delta);
        after.put("version", coupon.version() + 1);
        as.support().audit(ctx.storeId(), ctx.actorUserId(),
                PromotionSupport.SOURCE_APPROVAL_WORKER, "COUPON", coupon.id(),
                "COUPON_QUANTITY_INCREASED", before, after);
        as.support().emitCouponChanged(ctx.storeId(), coupon.id(), coupon.status(),
                coupon.version() + 1);
        ObjectNode result = as.support().mapper().createObjectNode();
        result.put("coupon_id", coupon.id());
        result.put("status", coupon.status());
        result.put("total_quantity", newTotal);
        result.put("delta", delta);
        result.put("version", coupon.version() + 1);
        return new ActionExecutionResult(result);
    }

    private void checkStatus(CouponRow coupon, boolean execution) {
        if (!Set.of("ACTIVE", "PAUSED").contains(coupon.status())) {
            throw PromotionActionSupport.failure(execution, "STATE_CONFLICT",
                    "仅 ACTIVE/PAUSED 优惠券可增发发行量");
        }
    }

    private void checkQuantity(CouponRow coupon, int delta, boolean execution) {
        if (delta < 1) {
            throw PromotionActionSupport.failure(execution, "APPROVAL_PARAMS_CHANGED",
                    "delta 必须大于等于 1");
        }
        long newTotal = (long) coupon.totalQuantity() + delta;
        if (newTotal > Integer.MAX_VALUE || newTotal < coupon.claimedQuantity()) {
            throw PromotionActionSupport.failure(execution, "STATE_CONFLICT", "增发后发行量不合法");
        }
    }

    private static int parseDelta(JsonNode params, boolean execution) {
        JsonNode node = params == null ? null : params.get("delta");
        if (node == null || !node.isIntegralNumber() || node.asLong() < 1
                || node.asLong() > Integer.MAX_VALUE) {
            if (execution) {
                throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false,
                        "delta 非法");
            }
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "delta 必须为正整数",
                    Map.of("field", "delta"));
        }
        return node.asInt();
    }
}
