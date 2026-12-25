package com.shopops.aftersales.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.aftersales.repository.RefundRows.RefundRow;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.common.error.ApiException;
import com.shopops.common.id.UuidV7;
import com.shopops.common.json.JsonCanonicalizer;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** Production ActionHandler for CREATE_COMPENSATION (D24): no inventory/fulfillment changes. */
@Component
public class CreateCompensationActionHandler extends AbstractRefundActionHandler {
    private final RefundProposalService proposalService;

    public CreateCompensationActionHandler(RefundActionSupport support,
                                           OutboxEventService outboxEventService,
                                           RefundProposalService proposalService) {
        super(support, outboxEventService);
        this.proposalService = proposalService;
    }

    @Override
    public String actionType() {
        return "CREATE_COMPENSATION";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        Input input = parseInput(ctx.rawParams(), false);
        OrderRow order = support.lockOrderForStore(input.orderId(), ctx.storeId(),
                ctx.requesterUserId());
        List<RefundRow> refunds = support.orderRefunds(order.id());
        try {
            support.pricingService().validateCompensation(order, refunds, input.amountCents(), null);
        } catch (ApiException ex) {
            throw ex;
        }
        LocalDateTime now = ctx.now();
        String refundId = UuidV7.nextString();
        String approvalId = ctx.approvalId() != null ? ctx.approvalId() : UuidV7.nextString();
        ObjectNode effective = support.objectNode();
        effective.put("refund_id", refundId);
        effective.put("order_id", order.id());
        effective.put("amount_cents", input.amountCents());
        effective.put("reason_code", input.reasonCode());
        effective.put("expected_order_version", order.version());
        RefundPricingService.Quote quote = new RefundPricingService.Quote("COMPENSATION",
                List.of(), 0L, 0L, input.amountCents(), input.reasonCode());
        String idemKey = JsonCanonicalizer.sha256Hex("CREATE_COMPENSATION|" + ctx.requestKey());
        proposalService.insertPendingRefund(order.storeId(), order.id(), "COMPENSATION",
                refundId, approvalId, ctx.requesterUserId(), idemKey, input.reasonCode(), null,
                quote, now, RefundActionSupport.SOURCE_OPS_API);
        String summary = RefundSupport.truncate(
                "服务补偿申请 " + input.amountCents() + " 分 订单 " + order.id(), 512);
        return new PreHookResult(effective, order.id(), order.version(), summary, ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        Input input = parseInput(ctx.params(), true);
        OrderRow order = support.orderRepository().findByIdForUpdate(input.orderId())
                .orElseThrow(() -> stateConflict("订单不存在"));
        if (!ctx.storeId().equals(order.storeId())) {
            throw stateConflict("订单与审批店铺不匹配");
        }
        if (ctx.expectedBizVersion() == null || order.version() != ctx.expectedBizVersion()) {
            throw versionConflict();
        }
        RefundRow refund = support.refundRepository().findByIdForUpdate(input.refundId())
                .orElseThrow(() -> stateConflict("退款单不存在"));
        verifyRefund(ctx, order, refund, input, "PENDING_APPROVAL");
        try {
            support.pricingService().validateCompensation(order, support.orderRefunds(order.id()),
                    refund.amountCents(), refund.id());
        } catch (ApiException ex) {
            throw new ActionExecutionException(ex.getErrorCode().code(), false, ex.getMessage());
        }
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        Input input = parseInput(ctx.params(), true);
        OrderRow order = support.orderRepository().findByIdForUpdate(input.orderId())
                .orElseThrow(() -> stateConflict("订单不存在"));
        if (!ctx.storeId().equals(order.storeId())) {
            throw stateConflict("订单与审批店铺不匹配");
        }
        if (ctx.expectedBizVersion() == null || order.version() != ctx.expectedBizVersion()) {
            throw versionConflict();
        }
        RefundRow refund = support.refundRepository().findByIdForUpdate(input.refundId())
                .orElseThrow(() -> stateConflict("退款单不存在"));
        verifyRefund(ctx, order, refund, input, "APPROVED");
        try {
            support.pricingService().validateCompensation(order, support.orderRefunds(order.id()),
                    refund.amountCents(), refund.id());
        } catch (ApiException ex) {
            throw new ActionExecutionException(ex.getErrorCode().code(), false, ex.getMessage());
        }
        LocalDateTime now = ctx.now();
        String paymentRefundNo = support.initiatePaymentRefund(refund.id(), refund.orderId(),
                refund.amountCents(), refund.reasonCode());
        int updated = support.refundRepository().markRefunding(refund.id(), "APPROVED",
                refund.version(), paymentRefundNo, now);
        if (updated != 1) {
            throw stateConflict("退款状态并发冲突");
        }
        support.auditStatus(refund, null, RefundActionSupport.SOURCE_APPROVAL_WORKER,
                "REFUND_REFUNDING", "APPROVED", "REFUNDING", null, now);
        ObjectNode result = support.objectNode();
        result.put("refund_id", refund.id());
        result.put("status", "REFUNDING");
        result.put("payment_refund_no", paymentRefundNo);
        return new ActionExecutionResult(result);
    }

    private void verifyRefund(ActionDecisionContext ctx, OrderRow order, RefundRow refund,
                              Input input, String expectedStatus) {
        if (!order.id().equals(refund.orderId()) || !ctx.storeId().equals(refund.storeId())
                || (refund.approvalId() != null && !refund.approvalId().equals(ctx.approvalId()))
                || !"COMPENSATION".equals(refund.refundType())) {
            throw stateConflict("退款单与审批不匹配");
        }
        if (!expectedStatus.equals(refund.status())) {
            throw stateConflict("退款单状态不可审批");
        }
        if (!input.orderId().equals(refund.orderId())
                || input.amountCents() != refund.amountCents()
                || !input.reasonCode().equals(refund.reasonCode())) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "补偿审批参数已变化");
        }
    }

    private void verifyRefund(ActionExecutionContext ctx, OrderRow order, RefundRow refund,
                              Input input, String expectedStatus) {
        if (!order.id().equals(refund.orderId()) || !ctx.storeId().equals(refund.storeId())
                || (refund.approvalId() != null && !refund.approvalId().equals(ctx.approvalId()))
                || !"COMPENSATION".equals(refund.refundType())) {
            throw stateConflict("退款单与审批不匹配");
        }
        if (!expectedStatus.equals(refund.status())) {
            throw stateConflict("退款单状态不可执行");
        }
        if (!input.orderId().equals(refund.orderId())
                || input.amountCents() != refund.amountCents()
                || !input.reasonCode().equals(refund.reasonCode())) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "补偿审批参数已变化");
        }
    }

    private Input parseInput(JsonNode params, boolean requireRefundId) {
        String orderId = text(params, "order_id");
        String refundId = text(params, "refund_id");
        String reasonCode = text(params, "reason_code");
        JsonNode amountNode = params == null ? null : params.get("amount_cents");
        if (orderId == null || (requireRefundId && refundId == null) || reasonCode == null
                || reasonCode.length() > 32 || amountNode == null || !amountNode.isIntegralNumber()) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "补偿审批参数非法");
        }
        long amount = amountNode.asLong();
        if (amount < 1) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "补偿金额非法");
        }
        return new Input(orderId, refundId, amount, reasonCode);
    }

    private record Input(String orderId, String refundId, long amountCents, String reasonCode) {
    }
}
