package com.shopops.aftersales.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.aftersales.repository.RefundRows.RefundRow;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionFailedContext;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared CREATE_REFUND/CREATE_COMPENSATION T11 decision and execution-failure writeback (D24 Q4):
 * approve -> APPROVED + refund.approved Outbox; reject -> REJECTED; revision/expire/cancel/execution
 * failure -> CANCELLED with reason + audit.
 */
public abstract class AbstractRefundActionHandler implements ActionHandler {
    protected final RefundActionSupport support;
    protected final OutboxEventService outboxEventService;

    protected AbstractRefundActionHandler(RefundActionSupport support,
                                          OutboxEventService outboxEventService) {
        this.support = support;
        this.outboxEventService = outboxEventService;
    }

    @Override
    public void onDecision(ActionDecisionContext ctx) {
        JsonNode params = ctx.params();
        String orderId = text(params, "order_id");
        String refundId = text(params, "refund_id");
        if (orderId == null || refundId == null) {
            return;
        }
        var orderOpt = support.orderRepository().findByIdForUpdate(orderId);
        if (orderOpt.isEmpty()) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "订单不存在");
        }
        RefundRow refund = support.refundRepository().findByIdForUpdate(refundId).orElse(null);
        if (refund == null) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "退款单不存在");
        }
        if (!ctx.storeId().equals(refund.storeId()) || !orderId.equals(refund.orderId())
                || (refund.approvalId() != null && !refund.approvalId().equals(ctx.approvalId()))) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "退款单与审批不匹配");
        }
        LocalDateTime now = ctx.now();
        String decision = ctx.decisionStatus();
        switch (decision == null ? "" : decision) {
            case "APPROVED" -> onApproved(ctx, refund, now);
            case "REJECTED" -> onRejected(refund, now);
            case "REVISION_REQUESTED" -> onRevision(refund, ctx.comment(), now);
            case "CANCELLED" -> onCancelled(refund, "APPROVAL_CANCELLED", now);
            case "EXPIRED" -> onCancelled(refund, "APPROVAL_EXPIRED", now);
            default -> {
            }
        }
    }

    private void onApproved(ActionDecisionContext ctx, RefundRow refund, LocalDateTime now) {
        if ("APPROVED".equals(refund.status())) {
            return;
        }
        if (!"PENDING_APPROVAL".equals(refund.status())) {
            throw new ApiException(ErrorCode.REFUND_STATE_CONFLICT, "退款单状态不可批准");
        }
        int updated = support.refundRepository().markApproved(refund.id(), refund.version(), now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.REFUND_STATE_CONFLICT, "退款状态并发冲突");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("refund_id", refund.id());
        payload.put("order_id", refund.orderId());
        payload.put("approval_id", ctx.approvalId());
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "refund.approved",
                refund.storeId(), "REFUND", refund.id(), refund.version() + 1, payload, null));
        support.auditStatus(refund, ctx.actorUserId(), RefundActionSupport.SOURCE_OPS_API,
                "REFUND_APPROVED", "PENDING_APPROVAL", "APPROVED", null, now);
    }

    private void onRejected(RefundRow refund, LocalDateTime now) {
        if (!"PENDING_APPROVAL".equals(refund.status())) {
            return;
        }
        int updated = support.refundRepository().markRejected(refund.id(), refund.version(), now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.REFUND_STATE_CONFLICT, "退款状态并发冲突");
        }
        support.auditStatus(refund, null, RefundActionSupport.SOURCE_OPS_API,
                "REFUND_REJECTED", "PENDING_APPROVAL", "REJECTED", null, now);
    }

    private void onRevision(RefundRow refund, String comment, LocalDateTime now) {
        if (!"PENDING_APPROVAL".equals(refund.status())) {
            return;
        }
        markCancelled(refund, "PENDING_APPROVAL", "APPROVAL_REVISION_REQUESTED", now);
    }

    private void onCancelled(RefundRow refund, String reason, LocalDateTime now) {
        if ("PENDING_APPROVAL".equals(refund.status())
                || "APPROVED".equals(refund.status())) {
            markCancelled(refund, refund.status(), reason, now);
        }
    }

    private void markCancelled(RefundRow refund, String expectedStatus, String reason,
                               LocalDateTime now) {
        int updated = support.refundRepository().markCancelled(refund.id(), expectedStatus,
                refund.version(), reason, now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.REFUND_STATE_CONFLICT, "退款状态并发冲突");
        }
        support.auditStatus(refund, null, RefundActionSupport.SOURCE_APPROVAL_WORKER,
                "REFUND_CANCELLED", expectedStatus, "CANCELLED", reason, now);
    }

    @Override
    public void onExecutionFailed(ActionExecutionFailedContext ctx) {
        JsonNode params = ctx.params();
        String orderId = text(params, "order_id");
        String refundId = text(params, "refund_id");
        if (orderId == null || refundId == null) {
            return;
        }
        support.orderRepository().findByIdForUpdate(orderId);
        RefundRow refund = support.refundRepository().findByIdForUpdate(refundId).orElse(null);
        if (refund == null || !"APPROVED".equals(refund.status())) {
            return;
        }
        String reason = ctx.errorMessage() != null && !ctx.errorMessage().isBlank()
                ? ctx.errorMessage() : ctx.errorType();
        reason = RefundSupport.truncate(
                reason == null || reason.isBlank() ? "APPROVAL_EXECUTION_FAILED" : reason, 512);
        int updated = support.refundRepository().markCancelled(refund.id(), "APPROVED",
                refund.version(), reason, ctx.now());
        if (updated == 1) {
            support.auditStatus(refund, null, RefundActionSupport.SOURCE_APPROVAL_WORKER,
                    "REFUND_CANCELLED", "APPROVED", "CANCELLED", reason, ctx.now());
        }
    }

    protected static String text(JsonNode node, String field) {
        if (node == null || !node.has(field) || !node.get(field).isTextual()) {
            return null;
        }
        String value = node.get(field).asText();
        return value.isBlank() ? null : value;
    }

    protected static ActionExecutionException stateConflict(String message) {
        return new ActionExecutionException("STATE_CONFLICT", false, message);
    }

    protected static ActionExecutionException versionConflict() {
        return new ActionExecutionException("VERSION_CONFLICT", false, "订单版本已变化");
    }
}
