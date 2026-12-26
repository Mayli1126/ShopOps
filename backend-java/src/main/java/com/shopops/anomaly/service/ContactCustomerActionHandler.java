package com.shopops.anomaly.service;

import com.shopops.anomaly.service.OrderAnomalyActionSupport.PreparedAction;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.common.support.OpsSupport;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/** T17 CONTACT_CUSTOMER (CONFIRMATION): creates consumer notification record, no direct delivery claim. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class ContactCustomerActionHandler implements ActionHandler {
    private final OrderAnomalyActionSupport support;

    public ContactCustomerActionHandler(OrderAnomalyActionSupport support) {
        this.support = support;
    }

    @Override
    public String actionType() {
        return OrderAnomalyActionSupport.CONTACT;
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        PreparedAction prepared = support.prepare(ctx.storeId(), ctx.requesterUserId(),
                actionType(), ctx.rawParams(), null, false, ctx.now(), "/api/ops/actions");
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : prepared.summary();
        return new PreHookResult(prepared.effectiveParams(), prepared.order().id(),
                prepared.order().version(), summary, ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        support.validateEffective(ctx.storeId(), ctx.actorUserId(), actionType(), ctx.params(),
                ctx.expectedBizVersion());
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        LocalDateTime now = ctx.now();
        return support.execute(ctx.storeId(), ctx.actorUserId(), ctx.requesterUserId(), actionType(),
                ctx.params(), ctx.approvalId(), OpsSupport.SOURCE_APPROVAL_WORKER, null, now)
                .executionResult();
    }
}
