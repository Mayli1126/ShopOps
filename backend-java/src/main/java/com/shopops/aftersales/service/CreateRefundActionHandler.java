package com.shopops.aftersales.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.aftersales.repository.RefundRows.RefundRow;
import com.shopops.aftersales.repository.ReturnOrderRows.ReturnOrderRow;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.json.JsonCanonicalizer;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.order.repository.OrderRows.OrderItemRow;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Production ActionHandler for CREATE_REFUND (D24): preHook creates refund, executor starts refund/return. */
@Component
public class CreateRefundActionHandler extends AbstractRefundActionHandler {
    private final RefundProposalService proposalService;

    public CreateRefundActionHandler(RefundActionSupport support,
                                     OutboxEventService outboxEventService,
                                     RefundProposalService proposalService) {
        super(support, outboxEventService);
        this.proposalService = proposalService;
    }

    @Override
    public String actionType() {
        return "CREATE_REFUND";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        Input input = parseInput(ctx.rawParams(), false);
        OrderRow order = support.lockOrderForStore(input.orderId(), ctx.storeId(),
                ctx.requesterUserId());
        LocalDateTime now = ctx.now();
        List<OrderItemRow> items = support.orderItems(order.id());
        var quote = quote(order, items, input.itemIds(), input.refundType(), input.reasonCode(),
                null, now);
        String refundId = UuidV7.nextString();
        String approvalId = ctx.approvalId() != null ? ctx.approvalId() : UuidV7.nextString();
        ObjectNode effective = proposalService.buildEffectiveRefundParams(refundId, order.id(),
                input.refundType(), quote, input.reasonCode(), order.version());
        String idemKey = JsonCanonicalizer.sha256Hex("CREATE_REFUND|" + ctx.requestKey());
        proposalService.insertPendingRefund(order.storeId(), order.id(), input.refundType(),
                refundId, approvalId, ctx.requesterUserId(), idemKey, input.reasonCode(), null,
                quote, now, RefundActionSupport.SOURCE_OPS_API);
        String summary = RefundSupport.truncate(
                "退款申请 " + input.refundType() + " 订单 " + order.id(), 512);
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
        verifyRefundForApproval(ctx, order, refund, input);
        LocalDateTime now = ctx.now();
        List<OrderItemRow> items = support.orderItems(order.id());
        RefundPricingService.Quote quote = safeQuote(order, items, input.itemIds(),
                input.refundType(), input.reasonCode(), refund.id(), now);
        verifyQuoteMatchesRefund(refund, quote);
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
        verifyRefundForExecution(ctx, order, refund, input);
        LocalDateTime now = ctx.now();
        List<OrderItemRow> items = support.orderItems(order.id());
        RefundPricingService.Quote quote = safeQuote(order, items, input.itemIds(),
                input.refundType(), input.reasonCode(), refund.id(), now);
        verifyQuoteMatchesRefund(refund, quote);

        ObjectNode result = support.objectNode();
        result.put("refund_id", refund.id());
        if ("RETURN_REFUND".equals(refund.refundType())) {
            int updated = support.refundRepository().markAwaitingReturn(refund.id(),
                    refund.version(), now);
            if (updated != 1) {
                throw stateConflict("退款状态并发冲突");
            }
            String returnId = UuidV7.nextString();
            support.returnOrderRepository().insert(new ReturnOrderRow(returnId, refund.id(),
                    refund.storeId(), refund.orderId(), null, "CREATED", null, null, null, null,
                    null, null, 0L, now, now));
            support.auditStatus(refund, null, RefundActionSupport.SOURCE_APPROVAL_WORKER,
                    "REFUND_AWAITING_RETURN", "APPROVED", "AWAITING_RETURN", null, now);
            support.auditReturn(refund.storeId(), returnId, refund.id(), refund.orderId(), null,
                    RefundActionSupport.SOURCE_APPROVAL_WORKER, "RETURN_ORDER_CREATED", null,
                    "CREATED", now);
            result.put("status", "AWAITING_RETURN");
            result.put("return_order_id", returnId);
        } else {
            String paymentRefundNo = support.initiatePaymentRefund(refund.id(), refund.orderId(),
                    refund.amountCents(), refund.reasonCode());
            int updated = support.refundRepository().markRefunding(refund.id(), "APPROVED",
                    refund.version(), paymentRefundNo, now);
            if (updated != 1) {
                throw stateConflict("退款状态并发冲突");
            }
            support.auditStatus(refund, null, RefundActionSupport.SOURCE_APPROVAL_WORKER,
                    "REFUND_REFUNDING", "APPROVED", "REFUNDING", null, now);
            result.put("status", "REFUNDING");
            result.put("payment_refund_no", paymentRefundNo);
        }
        return new ActionExecutionResult(result);
    }

    private RefundPricingService.Quote quote(OrderRow order, List<OrderItemRow> items,
                                             List<String> itemIds, String refundType,
                                             String reasonCode, String excludeRefundId,
                                             LocalDateTime now) {
        return support.pricingService().quoteRefund(order, items, support.orderRefunds(order.id()),
                support.occupiedItems(order.id()), refundType, itemIds, reasonCode,
                excludeRefundId, now);
    }

    private RefundPricingService.Quote safeQuote(OrderRow order, List<OrderItemRow> items,
                                                 List<String> itemIds, String refundType,
                                                 String reasonCode, String excludeRefundId,
                                                 LocalDateTime now) {
        try {
            return quote(order, items, itemIds, refundType, reasonCode, excludeRefundId, now);
        } catch (ApiException ex) {
            throw fromApi(ex);
        }
    }

    private void verifyRefundForApproval(ActionDecisionContext ctx, OrderRow order,
                                         RefundRow refund, Input input) {
        if (!order.id().equals(refund.orderId()) || !ctx.storeId().equals(refund.storeId())
                || (refund.approvalId() != null && !refund.approvalId().equals(ctx.approvalId()))) {
            throw stateConflict("退款单与审批不匹配");
        }
        if (!"PENDING_APPROVAL".equals(refund.status())) {
            throw stateConflict("退款单状态不可审批");
        }
        verifyRefundTypeAndParams(refund, input);
    }

    private void verifyRefundForExecution(ActionExecutionContext ctx, OrderRow order,
                                          RefundRow refund, Input input) {
        if (!order.id().equals(refund.orderId()) || !ctx.storeId().equals(refund.storeId())
                || (refund.approvalId() != null && !refund.approvalId().equals(ctx.approvalId()))) {
            throw stateConflict("退款单与审批不匹配");
        }
        if (!"APPROVED".equals(refund.status())) {
            throw stateConflict("退款单状态不可执行");
        }
        verifyRefundTypeAndParams(refund, input);
    }

    private void verifyRefundTypeAndParams(RefundRow refund, Input input) {
        if (!input.refundType().equals(refund.refundType())) {
            throw paramsChanged();
        }
        if (!input.reasonCode().equals(refund.reasonCode())) {
            throw paramsChanged();
        }
        if (refund.itemRefundCents() < 0 || refund.freightRefundCents() < 0
                || refund.amountCents() != refund.itemRefundCents() + refund.freightRefundCents()) {
            throw paramsChanged();
        }
    }

    private void verifyQuoteMatchesRefund(RefundRow refund, RefundPricingService.Quote quote) {
        if (quote.amountCents() != refund.amountCents()
                || quote.itemRefundCents() != refund.itemRefundCents()
                || quote.freightRefundCents() != refund.freightRefundCents()) {
            throw paramsChanged();
        }
        var storedItems = support.refundItemRepository().listByRefundId(refund.id());
        if (storedItems.size() != quote.items().size()) {
            throw paramsChanged();
        }
        Map<String, Long> stored = new HashMap<>();
        for (var item : storedItems) {
            stored.put(item.orderItemId(), item.amountCents());
        }
        for (RefundPricingService.QuotedItem item : quote.items()) {
            Long amount = stored.get(item.orderItemId());
            if (amount == null || amount != item.amountCents()) {
                throw paramsChanged();
            }
        }
    }

    private Input parseInput(JsonNode params, boolean requireRefundId) {
        String orderId = text(params, "order_id");
        String refundId = text(params, "refund_id");
        String refundType = text(params, "refund_type");
        String reasonCode = text(params, "reason_code");
        if (orderId == null || (requireRefundId && refundId == null) || refundType == null
                || reasonCode == null
                || !RefundSupport.CONSUMER_REFUND_TYPES.contains(refundType)
                || !RefundSupport.REASON_CODES.contains(reasonCode)) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "退款审批参数非法");
        }
        List<String> itemIds = new ArrayList<>();
        JsonNode items = params.get("items");
        if (items == null || !items.isArray() || items.isEmpty()) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "退款明细为空");
        }
        Set<String> unique = new HashSet<>();
        for (JsonNode item : items) {
            String itemId = text(item, "order_item_id");
            if (itemId == null || !RefundSupport.isUuid(itemId) || !unique.add(itemId)) {
                throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "退款明细非法");
            }
            itemIds.add(itemId);
        }
        return new Input(orderId, refundId, refundType, reasonCode, itemIds);
    }

    private static ActionExecutionException paramsChanged() {
        return new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "退款审批参数已变化");
    }

    private static ActionExecutionException fromApi(ApiException ex) {
        return new ActionExecutionException(ex.getErrorCode().code(), false, ex.getMessage());
    }

    private record Input(String orderId, String refundId, String refundType, String reasonCode,
                         List<String> itemIds) {
    }
}
