package com.shopops.aftersales.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.aftersales.dto.InspectionRequest;
import com.shopops.aftersales.dto.ManualCloseRequest;
import com.shopops.aftersales.dto.RefundResponse;
import com.shopops.aftersales.dto.ReturnOrderResponse;
import com.shopops.aftersales.dto.ReturnShipmentRequest;
import com.shopops.aftersales.repository.RefundItemRepository;
import com.shopops.aftersales.repository.RefundRepository;
import com.shopops.aftersales.repository.RefundRows.RefundItemRow;
import com.shopops.aftersales.repository.RefundRows.RefundRow;
import com.shopops.aftersales.repository.ReturnOrderRepository;
import com.shopops.aftersales.repository.ReturnOrderRows.ReturnOrderRow;
import com.shopops.approval.repository.ApprovalRepository;
import com.shopops.approval.repository.ApprovalRows.ApprovalRow;
import com.shopops.approval.service.ApprovalEventService;
import com.shopops.authz.StoreAuthzService;
import com.shopops.authz.StoreRole;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.common.json.JsonCanonicalizer;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.trace.TraceContext;
import com.shopops.common.trace.TraceContextHolder;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * D24 refund lifecycle writes: consumer cancel/return-shipment, ops return-received/inspection/
 * manual-close. All writes are idempotent and use the global lock order order -> refund ->
 * return_order (PENDING_APPROVAL cancel locks approval before order).
 */
@Service
public class RefundManagementService {
    private final OrderRepository orderRepository;
    private final RefundRepository refundRepository;
    private final RefundItemRepository refundItemRepository;
    private final ReturnOrderRepository returnOrderRepository;
    private final RefundViewMapper viewMapper;
    private final RefundActionSupport actionSupport;
    private final RefundQueryService queryService;
    private final ApprovalRepository approvalRepository;
    private final ApprovalEventService approvalEventService;
    private final StoreAuthzService authzService;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final OutboxEventService outboxEventService;
    private final SecurityAuditService securityAuditService;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public RefundManagementService(OrderRepository orderRepository,
                                   RefundRepository refundRepository,
                                   RefundItemRepository refundItemRepository,
                                   ReturnOrderRepository returnOrderRepository,
                                   RefundViewMapper viewMapper,
                                   RefundActionSupport actionSupport,
                                   RefundQueryService queryService,
                                   ApprovalRepository approvalRepository,
                                   ApprovalEventService approvalEventService,
                                   StoreAuthzService authzService,
                                   HttpIdempotencyCoordinator idempotencyCoordinator,
                                   OutboxEventService outboxEventService,
                                   SecurityAuditService securityAuditService,
                                   JdbcTemplate jdbcTemplate,
                                   ObjectMapper objectMapper,
                                   PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.refundRepository = refundRepository;
        this.refundItemRepository = refundItemRepository;
        this.returnOrderRepository = returnOrderRepository;
        this.viewMapper = viewMapper;
        this.actionSupport = actionSupport;
        this.queryService = queryService;
        this.approvalRepository = approvalRepository;
        this.approvalEventService = approvalEventService;
        this.authzService = authzService;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.outboxEventService = outboxEventService;
        this.securityAuditService = securityAuditService;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public Result<RefundResponse> cancel(String userId, String refundId, String idempotencyKey) {
        requireRefundId(refundId);
        RefundSupport.validateIdempotencyKey(idempotencyKey);
        String scope = "POST:/api/mall/refunds/" + refundId + "/cancel:" + userId;
        String hash = JsonCanonicalizer.sha256Hex("{}");
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                null, scope, idempotencyKey, hash, "REFUND");
        if (claim.replay()) {
            return new Result<>(parseRefundReplay(claim.responseBodyJson()), 200);
        }
        try {
            RefundResponse response = transactionTemplate.execute(tx ->
                    cancelInTx(userId, refundId, scope, idempotencyKey));
            return new Result<>(response, 200);
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private RefundResponse cancelInTx(String userId, String refundId, String scope,
                                      String idempotencyKey) {
        RefundRow snapshot = refundRepository.findById(refundId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        OrderRow owned = orderRepository.findOwnedById(snapshot.orderId(), userId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if ("PENDING_APPROVAL".equals(snapshot.status())) {
            ApprovalRow approval = snapshot.approvalId() == null ? null
                    : approvalRepository.findByIdForUpdate(snapshot.approvalId()).orElse(null);
            OrderRow order = orderRepository.findOwnedByIdForUpdate(owned.id(), userId)
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
            RefundRow refund = refundRepository.findByIdForUpdate(refundId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
            if (!"PENDING_APPROVAL".equals(refund.status())) {
                throw RefundSupport.refundStateConflict("当前退款状态不可取消");
            }
            if (approval != null) {
                cancelLinkedApproval(approval, userId, now);
            }
            int updated = refundRepository.markCancelled(refund.id(), "PENDING_APPROVAL",
                    refund.version(), "USER_CANCELLED", now);
            if (updated != 1) {
                throw RefundSupport.refundStateConflict("退款状态并发冲突");
            }
            actionSupport.auditStatus(refund, userId, "MALL_API", "REFUND_CANCELLED",
                    "PENDING_APPROVAL", "CANCELLED", "USER_CANCELLED", now);
        } else if ("AWAITING_RETURN".equals(snapshot.status())) {
            OrderRow order = orderRepository.findOwnedByIdForUpdate(owned.id(), userId)
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
            RefundRow refund = refundRepository.findByIdForUpdate(refundId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
            ReturnOrderRow returnOrder = returnOrderRepository.findByRefundIdForUpdate(refundId)
                    .orElseThrow(() -> RefundSupport.refundStateConflict("退货单不存在"));
            if (!"AWAITING_RETURN".equals(refund.status())
                    || !"CREATED".equals(returnOrder.status())) {
                throw RefundSupport.refundStateConflict("退货已寄出或当前状态不可取消");
            }
            int returnUpdated = returnOrderRepository.markCancelled(returnOrder.id(),
                    returnOrder.version(), now);
            if (returnUpdated != 1) {
                throw RefundSupport.refundStateConflict("退货单状态并发冲突");
            }
            int updated = refundRepository.markCancelled(refund.id(), "AWAITING_RETURN",
                    refund.version(), "USER_CANCELLED", now);
            if (updated != 1) {
                throw RefundSupport.refundStateConflict("退款状态并发冲突");
            }
            actionSupport.auditReturn(refund.storeId(), returnOrder.id(), refund.id(),
                    refund.orderId(), userId, "MALL_API", "RETURN_ORDER_CANCELLED", "CREATED",
                    "CANCELLED", now);
            actionSupport.auditStatus(refund, userId, "MALL_API", "REFUND_CANCELLED",
                    "AWAITING_RETURN", "CANCELLED", "USER_CANCELLED", now);
        } else {
            throw RefundSupport.refundStateConflict("当前退款状态不可取消");
        }
        RefundResponse response = viewMapper.toResponse(refundRepository.findById(refundId)
                .orElseThrow(() -> new ApiException(ErrorCode.INTERNAL_ERROR, "退款单不存在")));
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                "REFUND", refundId);
        return response;
    }

    private void cancelLinkedApproval(ApprovalRow approval, String userId, LocalDateTime now) {
        if (!"PENDING".equals(approval.status())) {
            if ("CANCELLED".equals(approval.status()) || "EXPIRED".equals(approval.status())
                    || "REJECTED".equals(approval.status())
                    || "REVISION_REQUESTED".equals(approval.status())) {
                return;
            }
            throw RefundSupport.refundStateConflict("关联审批状态不可取消");
        }
        int updated = approvalRepository.transitionDecision(approval.id(), "PENDING", "CANCELLED",
                userId, now, "USER_CANCELLED_REFUND", approval.version(), now);
        if (updated != 1) {
            throw RefundSupport.refundStateConflict("审批状态并发冲突");
        }
        approvalEventService.appendEvent(approval.storeId(), approval.id(), "CANCELLED", userId,
                "用户取消退款申请", now);
        approvalEventService.appendAudit(approval.storeId(), approval.id(), approval.agentRunId(),
                "USER", userId, "MALL_API", "APPROVAL_CANCELLED", Map.of("status", "PENDING"),
                approvalEventService.auditSnapshot(approval, "CANCELLED", "USER_CANCELLED_REFUND"));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approval_id", approval.id());
        payload.put("approval_mode", approval.approvalMode());
        payload.put("action_type", approval.actionType());
        payload.put("status", "CANCELLED");
        approvalEventService.appendOutbox("approval.decided", approval.storeId(), approval.id(),
                approval.version() + 1, payload);
    }

    public Result<ReturnOrderResponse> returnShipment(String userId, String refundId,
                                                      String idempotencyKey,
                                                      ReturnShipmentRequest request) {
        requireRefundId(refundId);
        RefundSupport.validateIdempotencyKey(idempotencyKey);
        String trackingNo = validateTrackingNo(request == null ? null : request.trackingNo());
        String scope = "POST:/api/mall/refunds/" + refundId + "/return-shipment:" + userId;
        String hash = hashNode("return-shipment:" + trackingNo);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                null, scope, idempotencyKey, hash, "RETURN_ORDER");
        if (claim.replay()) {
            return new Result<>(parseReturnReplay(claim.responseBodyJson()), 200);
        }
        try {
            ReturnOrderResponse response = transactionTemplate.execute(tx ->
                    returnShipmentInTx(userId, refundId, trackingNo, scope, idempotencyKey));
            return new Result<>(response, 200);
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private ReturnOrderResponse returnShipmentInTx(String userId, String refundId, String trackingNo,
                                                   String scope, String idempotencyKey) {
        RefundRow snapshot = refundRepository.findById(refundId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        OrderRow owned = orderRepository.findOwnedById(snapshot.orderId(), userId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        OrderRow order = orderRepository.findOwnedByIdForUpdate(owned.id(), userId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        RefundRow refund = refundRepository.findByIdForUpdate(refundId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        ReturnOrderRow returnOrder = returnOrderRepository.findByRefundIdForUpdate(refundId)
                .orElseThrow(() -> RefundSupport.refundStateConflict("退货单不存在"));
        if (!"AWAITING_RETURN".equals(refund.status())
                || !"CREATED".equals(returnOrder.status())) {
            throw RefundSupport.refundStateConflict("当前状态不可提交退货物流");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        int updated = returnOrderRepository.markInTransit(returnOrder.id(), returnOrder.version(),
                trackingNo, now, now);
        if (updated != 1) {
            throw RefundSupport.refundStateConflict("退货单状态并发冲突");
        }
        actionSupport.auditReturn(refund.storeId(), returnOrder.id(), refund.id(), refund.orderId(),
                userId, "MALL_API", "RETURN_SHIPMENT_SUBMITTED", "CREATED", "IN_TRANSIT", now);
        ReturnOrderResponse response = viewMapper.toReturnOrderResponse(
                returnOrderRepository.findByRefundId(refundId).orElseThrow());
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                "RETURN_ORDER", returnOrder.id());
        return response;
    }

    public Result<ReturnOrderResponse> opsReturnReceived(String userId, String storeId,
                                                         String refundId, String idempotencyKey) {
        requireRefundId(refundId);
        RefundSupport.validateIdempotencyKey(idempotencyKey);
        requireRole(userId, storeId, List.of(StoreRole.STORE_ADMIN, StoreRole.OPS, StoreRole.CS));
        queryService.requireStoreRefund(userId, storeId, refundId);
        String scope = "POST:/api/ops/refunds/" + refundId + "/return-received:" + userId;
        String hash = JsonCanonicalizer.sha256Hex("{}");
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                storeId, scope, idempotencyKey, hash, "RETURN_ORDER");
        if (claim.replay()) {
            return new Result<>(parseReturnReplay(claim.responseBodyJson()), 200);
        }
        try {
            ReturnOrderResponse response = transactionTemplate.execute(tx ->
                    opsReturnReceivedInTx(userId, storeId, refundId, scope, idempotencyKey));
            return new Result<>(response, 200);
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private ReturnOrderResponse opsReturnReceivedInTx(String userId, String storeId, String refundId,
                                                      String scope, String idempotencyKey) {
        RefundRow snapshot = refundRepository.findById(refundId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        OrderRow order = orderRepository.findByIdForUpdate(snapshot.orderId()).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
        if (!storeId.equals(order.storeId())) {
            throw crossStore(userId, order.storeId(), "order_belongs_to_other_store");
        }
        RefundRow refund = refundRepository.findByIdForUpdate(refundId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        if (!storeId.equals(refund.storeId())) {
            throw crossStore(userId, refund.storeId(), "refund_belongs_to_other_store");
        }
        ReturnOrderRow returnOrder = returnOrderRepository.findByRefundIdForUpdate(refundId)
                .orElseThrow(() -> RefundSupport.refundStateConflict("退货单不存在"));
        if (!"AWAITING_RETURN".equals(refund.status())
                || (!"CREATED".equals(returnOrder.status())
                && !"IN_TRANSIT".equals(returnOrder.status()))) {
            throw RefundSupport.refundStateConflict("当前状态不可标记退货收到");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        int returnUpdated = returnOrderRepository.markInspecting(returnOrder.id(),
                returnOrder.version(), now, now);
        if (returnUpdated != 1) {
            throw RefundSupport.refundStateConflict("退货单状态并发冲突");
        }
        int refundUpdated = refundRepository.markInspecting(refund.id(), refund.version(), now);
        if (refundUpdated != 1) {
            throw RefundSupport.refundStateConflict("退款状态并发冲突");
        }
        actionSupport.auditReturn(refund.storeId(), returnOrder.id(), refund.id(), refund.orderId(),
                userId, RefundActionSupport.SOURCE_OPS_API, "RETURN_RECEIVED", returnOrder.status(),
                "INSPECTING", now);
        actionSupport.auditStatus(refund, userId, RefundActionSupport.SOURCE_OPS_API,
                "REFUND_INSPECTING", "AWAITING_RETURN", "INSPECTING", null, now);
        ReturnOrderResponse response = viewMapper.toReturnOrderResponse(
                returnOrderRepository.findByRefundId(refundId).orElseThrow());
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                "RETURN_ORDER", returnOrder.id());
        return response;
    }

    public Result<RefundResponse> opsInspection(String userId, String storeId, String refundId,
                                                String idempotencyKey, InspectionRequest request) {
        requireRefundId(refundId);
        RefundSupport.validateIdempotencyKey(idempotencyKey);
        ValidatedInspection input = validateInspection(request);
        requireRole(userId, storeId, List.of(StoreRole.STORE_ADMIN, StoreRole.OPS));
        queryService.requireStoreRefund(userId, storeId, refundId);
        String scope = "POST:/api/ops/refunds/" + refundId + "/inspection:" + userId;
        String hash = inspectionHash(input);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                storeId, scope, idempotencyKey, hash, "REFUND");
        if (claim.replay()) {
            return new Result<>(parseRefundReplay(claim.responseBodyJson()), 200);
        }
        try {
            RefundResponse response = transactionTemplate.execute(tx ->
                    opsInspectionInTx(userId, storeId, refundId, input, scope, idempotencyKey));
            return new Result<>(response, 200);
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private RefundResponse opsInspectionInTx(String userId, String storeId, String refundId,
                                             ValidatedInspection input, String scope,
                                             String idempotencyKey) {
        RefundRow snapshot = refundRepository.findById(refundId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        OrderRow order = orderRepository.findByIdForUpdate(snapshot.orderId()).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
        if (!storeId.equals(order.storeId())) {
            throw crossStore(userId, order.storeId(), "order_belongs_to_other_store");
        }
        RefundRow refund = refundRepository.findByIdForUpdate(refundId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        if (!storeId.equals(refund.storeId())) {
            throw crossStore(userId, refund.storeId(), "refund_belongs_to_other_store");
        }
        ReturnOrderRow returnOrder = returnOrderRepository.findByRefundIdForUpdate(refundId)
                .orElseThrow(() -> RefundSupport.refundStateConflict("退货单不存在"));
        if (!"INSPECTING".equals(refund.status()) || !"INSPECTING".equals(returnOrder.status())) {
            throw RefundSupport.refundStateConflict("当前状态不可提交质检结果");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String result = input.result();
        if ("PASS".equals(result)) {
            String paymentRefundNo = actionSupport.initiatePaymentRefund(refund.id(),
                    refund.orderId(), refund.amountCents(), refund.reasonCode());
            int returnUpdated = returnOrderRepository.markInspected(returnOrder.id(),
                    returnOrder.version(), "PASS", userId, input.notes(), now, now);
            if (returnUpdated != 1) {
                throw RefundSupport.refundStateConflict("退货单状态并发冲突");
            }
            int refundUpdated = refundRepository.markRefunding(refund.id(), "INSPECTING",
                    refund.version(), paymentRefundNo, now);
            if (refundUpdated != 1) {
                throw RefundSupport.refundStateConflict("退款状态并发冲突");
            }
            restockOnce(refund, userId, now);
            writeInspectionOutbox(refund, returnOrder.id(), "PASS", returnOrder.version() + 1);
            actionSupport.auditReturn(refund.storeId(), returnOrder.id(), refund.id(),
                    refund.orderId(), userId, RefundActionSupport.SOURCE_OPS_API,
                    "RETURN_INSPECTION_UPDATED", "INSPECTING", "PASSED", now,
                    inspectionExtra(input));
            actionSupport.auditStatus(refund, userId, RefundActionSupport.SOURCE_OPS_API,
                    "REFUND_REFUNDING", "INSPECTING", "REFUNDING", null, now);
        } else {
            int returnUpdated = returnOrderRepository.markInspected(returnOrder.id(),
                    returnOrder.version(), "FAIL", userId, input.notes(), now, now);
            if (returnUpdated != 1) {
                throw RefundSupport.refundStateConflict("退货单状态并发冲突");
            }
            String failureReason = RefundSupport.truncate(input.notes(), 512);
            int refundUpdated = refundRepository.markFailedFromInspecting(refund.id(),
                    refund.version(), failureReason, now);
            if (refundUpdated != 1) {
                throw RefundSupport.refundStateConflict("退款状态并发冲突");
            }
            writeInspectionOutbox(refund, returnOrder.id(), "FAIL", returnOrder.version() + 1);
            actionSupport.auditReturn(refund.storeId(), returnOrder.id(), refund.id(),
                    refund.orderId(), userId, RefundActionSupport.SOURCE_OPS_API,
                    "RETURN_INSPECTION_UPDATED", "INSPECTING", "FAILED", now,
                    inspectionExtra(input));
            actionSupport.auditStatus(refund, userId, RefundActionSupport.SOURCE_OPS_API,
                    "REFUND_FAILED", "INSPECTING", "FAILED", failureReason, now);
        }
        RefundResponse response = viewMapper.toResponse(refundRepository.findById(refundId)
                .orElseThrow(() -> new ApiException(ErrorCode.INTERNAL_ERROR, "退款单不存在")));
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                "REFUND", refundId);
        return response;
    }

    private void restockOnce(RefundRow refund, String userId, LocalDateTime now) {
        Integer existing = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory_logs WHERE biz_type = 'REFUND' AND biz_id = ? "
                        + "AND change_type = 'REFUND_RESTOCK'", Integer.class, refund.id());
        if (existing != null && existing > 0) {
            return;
        }
        List<RefundItemRow> items = refundItemRepository.listByRefundId(refund.id());
        for (RefundItemRow item : items) {
            int updated = jdbcTemplate.update(
                    "UPDATE inventory SET on_hand = on_hand + ?, version = version + 1, "
                            + "updated_at = ? WHERE store_id = ? AND sku_id = ?",
                    item.quantity(), Timestamp.valueOf(now), refund.storeId(), item.skuId());
            if (updated != 1) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR, "回库库存更新失败");
            }
            Map<String, Object> state = jdbcTemplate.queryForMap(
                    "SELECT on_hand, reserved, locked FROM inventory WHERE store_id = ? AND sku_id = ?",
                    refund.storeId(), item.skuId());
            long afterOnHand = ((Number) state.get("on_hand")).longValue();
            long reserved = ((Number) state.get("reserved")).longValue();
            long locked = ((Number) state.get("locked")).longValue();
            String beforeJson = toJson(inventoryState(afterOnHand - item.quantity(), reserved, locked));
            String afterJson = toJson(inventoryState(afterOnHand, reserved, locked));
            String traceId = TraceContextHolder.current().map(TraceContext::traceId).orElse(null);
            jdbcTemplate.update(
                    "INSERT INTO inventory_logs (id, store_id, sku_id, change_type, delta_on_hand, "
                            + "delta_reserved, delta_locked, before_json, after_json, biz_type, biz_id, "
                            + "operator_id, source, trace_id, created_at, updated_at) "
                            + "VALUES (?, ?, ?, 'REFUND_RESTOCK', ?, 0, 0, ?, ?, 'REFUND', ?, ?, "
                            + "'OPS_INSPECTION', ?, ?, ?)",
                    UuidV7.nextString(), refund.storeId(), item.skuId(), item.quantity(), beforeJson,
                    afterJson, refund.id(), userId, traceId, Timestamp.valueOf(now),
                    Timestamp.valueOf(now));
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("refund_id", refund.id());
        after.put("order_id", refund.orderId());
        after.put("item_count", items.size());
        after.put("change_type", "REFUND_RESTOCK");
        securityAuditService.recordStore(refund.storeId(), "USER", userId,
                RefundActionSupport.SOURCE_OPS_API, "REFUND", refund.id(), "REFUND_RESTOCKED",
                null, after);
    }

    private void writeInspectionOutbox(RefundRow refund, String returnOrderId, String result,
                                       long aggregateVersion) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("refund_id", refund.id());
        payload.put("return_order_id", returnOrderId);
        payload.put("inspection_result", result);
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "return.inspection.updated", refund.storeId(), "RETURN_ORDER", returnOrderId,
                aggregateVersion, payload, null));
    }

    public Result<RefundResponse> opsManualClose(String userId, String storeId, String refundId,
                                                 String idempotencyKey, ManualCloseRequest request) {
        requireRefundId(refundId);
        RefundSupport.validateIdempotencyKey(idempotencyKey);
        String reason = validateReason(request == null ? null : request.reason());
        requireRole(userId, storeId, List.of(StoreRole.STORE_ADMIN, StoreRole.OPS,
                StoreRole.APPROVER));
        queryService.requireStoreRefund(userId, storeId, refundId);
        String scope = "POST:/api/ops/refunds/" + refundId + "/manual-close:" + userId;
        String hash = hashNode("manual-close:" + reason);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                storeId, scope, idempotencyKey, hash, "REFUND");
        if (claim.replay()) {
            return new Result<>(parseRefundReplay(claim.responseBodyJson()), 200);
        }
        try {
            RefundResponse response = transactionTemplate.execute(tx ->
                    manualCloseInTx(userId, storeId, refundId, reason, scope, idempotencyKey));
            return new Result<>(response, 200);
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private RefundResponse manualCloseInTx(String userId, String storeId, String refundId,
                                           String reason, String scope, String idempotencyKey) {
        RefundRow snapshot = refundRepository.findById(refundId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        OrderRow order = orderRepository.findByIdForUpdate(snapshot.orderId()).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
        if (!storeId.equals(order.storeId())) {
            throw crossStore(userId, order.storeId(), "order_belongs_to_other_store");
        }
        RefundRow refund = refundRepository.findByIdForUpdate(refundId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "退款单不存在"));
        if (!storeId.equals(refund.storeId())) {
            throw crossStore(userId, refund.storeId(), "refund_belongs_to_other_store");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if ("REFUNDING".equals(refund.status())) {
            int updated = refundRepository.markFailedFromRefundingManual(refund.id(),
                    refund.version(), reason, now);
            if (updated != 1) {
                throw RefundSupport.refundStateConflict("退款状态并发冲突");
            }
            actionSupport.auditStatus(refund, userId, RefundActionSupport.SOURCE_OPS_API,
                    "REFUND_MANUAL_CLOSED", "REFUNDING", "FAILED", reason, now);
        } else if ("FAILED".equals(refund.status())) {
            actionSupport.auditStatus(refund, userId, RefundActionSupport.SOURCE_OPS_API,
                    "REFUND_MANUAL_CLOSED", "FAILED", "FAILED", reason, now);
        } else {
            throw RefundSupport.refundStateConflict("当前退款状态不可人工关闭");
        }
        RefundResponse response = viewMapper.toResponse(refundRepository.findById(refundId)
                .orElseThrow(() -> new ApiException(ErrorCode.INTERNAL_ERROR, "退款单不存在")));
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                "REFUND", refundId);
        return response;
    }

    private void requireRole(String userId, String storeId, List<StoreRole> roles) {
        if (!authzService.hasAnyRole(userId, storeId, roles)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "当前角色无权操作退款");
        }
    }

    private ApiException crossStore(String userId, String targetStoreId, String reason) {
        securityAuditService.recordAccessDenied(targetStoreId, userId,
                SecurityAuditService.SOURCE_OPS_API, "CROSS_STORE_ACCESS_DENIED", reason, null);
        return new ApiException(ErrorCode.CROSS_STORE_ACCESS,
                ErrorCode.CROSS_STORE_ACCESS.description());
    }

    private static void requireRefundId(String refundId) {
        if (!RefundSupport.isUuid(refundId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "退款单不存在");
        }
    }

    private static String validateTrackingNo(String raw) {
        if (raw == null) {
            throw RefundSupport.validation("tracking_no", "tracking_no 不能为空");
        }
        String value = raw.trim();
        if (value.isEmpty() || value.length() > 128) {
            throw RefundSupport.validation("tracking_no", "tracking_no 长度须为 1-128");
        }
        return value;
    }

    private static Map<String, Object> inspectionExtra(ValidatedInspection input) {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("notes_length", input.notes().length());
        if (input.evidence() != null) {
            extra.put("evidence", input.evidence());
        }
        return extra;
    }

    private static ValidatedInspection validateInspection(InspectionRequest request) {
        if (request == null) {
            throw RefundSupport.validation("body", "请求体不能为空");
        }
        if (!"PASS".equals(request.result()) && !"FAIL".equals(request.result())) {
            throw RefundSupport.validation("result", "result 仅支持 PASS/FAIL");
        }
        if (request.notes() == null) {
            throw RefundSupport.validation("notes", "notes 不能为空");
        }
        String notes = request.notes().trim();
        if (notes.isEmpty() || notes.length() > 2000) {
            throw RefundSupport.validation("notes", "notes 长度须为 1-2000");
        }
        JsonNode evidence = request.evidence();
        if (evidence != null && !evidence.isNull() && !evidence.isObject()) {
            throw RefundSupport.validation("evidence", "evidence 必须为 JSON 对象");
        }
        return new ValidatedInspection(request.result(), notes,
                evidence == null || evidence.isNull() ? null : evidence);
    }

    private static String validateReason(String raw) {
        if (raw == null) {
            throw RefundSupport.validation("reason", "reason 不能为空");
        }
        String value = raw.trim();
        if (value.isEmpty() || value.length() > 512) {
            throw RefundSupport.validation("reason", "reason 长度须为 1-512");
        }
        return value;
    }

    private String inspectionHash(ValidatedInspection input) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("result", input.result());
        node.put("notes", input.notes());
        if (input.evidence() != null) {
            node.set("evidence", input.evidence());
        }
        return JsonCanonicalizer.sha256Hex(node);
    }

    private String hashNode(String value) {
        return JsonCanonicalizer.sha256Hex(value);
    }

    private Map<String, Object> inventoryState(long onHand, long reserved, long locked) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("on_hand", onHand);
        map.put("reserved", reserved);
        map.put("locked", locked);
        return map;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize inventory log");
        }
    }

    private RefundResponse parseRefundReplay(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Stored idempotent response is empty");
        }
        try {
            return objectMapper.readValue(bodyJson, RefundResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to read stored refund response");
        }
    }

    private ReturnOrderResponse parseReturnReplay(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Stored idempotent response is empty");
        }
        try {
            return objectMapper.readValue(bodyJson, ReturnOrderResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to read stored return response");
        }
    }

    private record ValidatedInspection(String result, String notes, JsonNode evidence) {
    }

    public record Result<T>(T data, int httpStatus) {
    }
}
