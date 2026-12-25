package com.shopops.aftersales.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.aftersales.dto.RefundCreateRequest;
import com.shopops.aftersales.dto.RefundResponse;
import com.shopops.aftersales.repository.RefundItemRepository;
import com.shopops.aftersales.repository.RefundRepository;
import com.shopops.aftersales.repository.RefundRows.RefundItemInsert;
import com.shopops.aftersales.repository.RefundRows.RefundRow;
import com.shopops.approval.repository.ApprovalRepository;
import com.shopops.approval.repository.ApprovalRows.ApprovalRow;
import com.shopops.approval.service.ApprovalConfigService;
import com.shopops.approval.service.ApprovalEventService;
import com.shopops.approval.service.ApprovalParamsHasher;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.common.json.JsonCanonicalizer;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderItemRow;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Creates consumer refund requests and shared pending refund rows for CREATE_REFUND /
 * CREATE_COMPENSATION pre-hooks (D24). Approval row persistence for ops/agent proposals stays in
 * T11 ActionProposalService; consumer route writes the equivalent approval row directly.
 */
@Service
public class RefundProposalService {
    private static final String SOURCE_MALL = "MALL_API";
    private static final String SOURCE_OPS = "OPS_API";

    private final OrderRepository orderRepository;
    private final RefundRepository refundRepository;
    private final RefundItemRepository refundItemRepository;
    private final RefundPricingService pricingService;
    private final RefundViewMapper viewMapper;
    private final ApprovalRepository approvalRepository;
    private final ApprovalConfigService approvalConfigService;
    private final ApprovalEventService approvalEventService;
    private final ApprovalParamsHasher paramsHasher;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final OutboxEventService outboxEventService;
    private final SecurityAuditService securityAuditService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public RefundProposalService(OrderRepository orderRepository,
                                 RefundRepository refundRepository,
                                 RefundItemRepository refundItemRepository,
                                 RefundPricingService pricingService,
                                 RefundViewMapper viewMapper,
                                 ApprovalRepository approvalRepository,
                                 ApprovalConfigService approvalConfigService,
                                 ApprovalEventService approvalEventService,
                                 ApprovalParamsHasher paramsHasher,
                                 HttpIdempotencyCoordinator idempotencyCoordinator,
                                 OutboxEventService outboxEventService,
                                 SecurityAuditService securityAuditService,
                                 ObjectMapper objectMapper,
                                 PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.refundRepository = refundRepository;
        this.refundItemRepository = refundItemRepository;
        this.pricingService = pricingService;
        this.viewMapper = viewMapper;
        this.approvalRepository = approvalRepository;
        this.approvalConfigService = approvalConfigService;
        this.approvalEventService = approvalEventService;
        this.paramsHasher = paramsHasher;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.outboxEventService = outboxEventService;
        this.securityAuditService = securityAuditService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public Result createConsumerRequest(String userId, String orderId, String idempotencyKey,
                                        RefundCreateRequest request) {
        if (!RefundSupport.isUuid(orderId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        RefundSupport.validateIdempotencyKey(idempotencyKey);
        ValidatedConsumerRequest input = validateRequest(request);
        String scope = "POST:/api/mall/orders/" + orderId + "/refund-requests:" + userId;
        String requestHash = requestHash(input);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                null, scope, idempotencyKey, requestHash, "REFUND");
        if (claim.replay()) {
            RefundResponse replay = parseReplay(claim.responseBodyJson());
            return new Result(replay, claim.responseStatus() == null ? 202 : claim.responseStatus());
        }
        try {
            RefundResponse response = transactionTemplate.execute(tx ->
                    createConsumerInTx(userId, orderId, idempotencyKey, input, scope));
            return new Result(response, 202);
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private RefundResponse createConsumerInTx(String userId, String orderId, String idempotencyKey,
                                              ValidatedConsumerRequest input, String scope) {
        OrderRow order = orderRepository.findOwnedByIdForUpdate(orderId, userId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        List<OrderItemRow> items = orderRepository.listOrderItems(orderId);
        List<RefundRow> refunds = refundRepository.listByOrderId(orderId);
        var occupied = refundItemRepository.listOccupiedByOrderId(orderId);
        List<String> itemIds = input.items().stream()
                .map(RefundCreateRequest.RefundItemRequest::orderItemId).toList();
        RefundPricingService.Quote quote = pricingService.quoteRefund(order, items, refunds,
                occupied, input.refundType(), itemIds, input.reasonCode(), null, now);

        String refundId = UuidV7.nextString();
        String approvalId = UuidV7.nextString();
        ObjectNode effective = buildEffectiveRefundParams(refundId, order.id(), input.refundType(),
                quote, input.reasonCode(), order.version());
        String paramsJson = toJson(effective);
        String paramsHash = paramsHasher.hash(effective);
        String requestKey = paramsHasher.requestKey("CREATE_REFUND", order.storeId(), userId,
                "mall-refund:" + orderId + ":" + idempotencyKey);
        String summary = RefundSupport.truncate(
                "消费者退款申请 " + input.refundType() + " 订单 " + orderId, 512);
        ApprovalConfigService.ApprovalConfig config =
                approvalConfigService.load(order.storeId());
        LocalDateTime expiresAt = now.plusHours(config.expiryHours());
        ApprovalRow approvalRow = new ApprovalRow(approvalId, order.storeId(), "APPROVAL",
                "CREATE_REFUND", "order", orderId, order.version(), paramsJson, paramsHash,
                requestKey, "HIGH", summary, null, userId, null, null, null, "PENDING", expiresAt,
                null, null, null, null, 0, null, null, null, null, null, 0L, now, now);
        approvalRepository.insertApproval(approvalRow);
        approvalEventService.appendEvent(order.storeId(), approvalId, "CREATED", userId, summary, now);
        approvalEventService.appendAudit(order.storeId(), approvalId, null, "USER", userId,
                SOURCE_MALL, "APPROVAL_CREATED", null,
                approvalEventService.auditSnapshot(approvalRow, "PENDING", summary));

        String idemKey = JsonCanonicalizer.sha256Hex("refund-request|" + scope + "|" + idempotencyKey);
        insertPendingRefund(order.storeId(), orderId, input.refundType(), refundId, approvalId,
                userId, idemKey, input.reasonCode(), input.reasonText(), quote, now, SOURCE_MALL);
        RefundResponse response = viewMapper.toResponse(refundRepository.findById(refundId)
                .orElseThrow(() -> new ApiException(ErrorCode.INTERNAL_ERROR, "退款单创建失败")));
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 202, response,
                "REFUND", refundId);
        return response;
    }

    /**
     * Shared pending-object writer used by CREATE_REFUND/CREATE_COMPENSATION pre-hooks inside the
     * T11 proposal transaction (approval row is inserted by ActionProposalService after preHook).
     */
    public RefundRow insertPendingRefund(String storeId, String orderId, String refundType,
                                         String refundId, String approvalId, String requesterUserId,
                                         String idemKey, String reasonCode, String reasonText,
                                         RefundPricingService.Quote quote, LocalDateTime now,
                                         String source) {
        String idempotencyKey = idemKey.length() <= 128 ? idemKey : idemKey.substring(0, 128);
        RefundRow row = new RefundRow(refundId, orderId, storeId, refundType, "PENDING_APPROVAL",
                reasonCode, reasonText, quote.amountCents(), quote.itemRefundCents(),
                quote.freightRefundCents(), approvalId, requesterUserId, idempotencyKey,
                null, null, null, null, null, 0L, now, now);
        refundRepository.insert(row);
        for (RefundPricingService.QuotedItem item : quote.items()) {
            refundItemRepository.insert(new RefundItemInsert(UuidV7.nextString(), storeId, refundId,
                    item.orderItemId(), item.quantity(), item.amountCents()), now);
        }
        writeRequestedOutboxAndAuditInternal(row, source, now);
        return row;
    }

    public ObjectNode buildEffectiveRefundParams(String refundId, String orderId,
                                                 String refundType,
                                                 RefundPricingService.Quote quote,
                                                 String reasonCode, long expectedOrderVersion) {
        ObjectNode params = objectMapper.createObjectNode();
        params.put("refund_id", refundId);
        params.put("order_id", orderId);
        params.put("refund_type", refundType);
        ArrayNode itemsArr = params.putArray("items");
        for (RefundPricingService.QuotedItem item : quote.items()) {
            ObjectNode node = itemsArr.addObject();
            node.put("order_item_id", item.orderItemId());
        }
        params.put("amount_cents", quote.amountCents());
        params.put("item_refund_cents", quote.itemRefundCents());
        params.put("freight_refund_cents", quote.freightRefundCents());
        params.put("reason_code", reasonCode);
        params.put("expected_order_version", expectedOrderVersion);
        return params;
    }

    public String sourceOps() {
        return SOURCE_OPS;
    }

    private void writeRequestedOutboxAndAuditInternal(RefundRow row, String source,
                                                      LocalDateTime now) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("refund_id", row.id());
        payload.put("order_id", row.orderId());
        payload.put("refund_type", row.refundType());
        payload.put("amount_cents", row.amountCents());
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "refund.requested",
                row.storeId(), "REFUND", row.id(), row.version(), payload, null));
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("refund_id", row.id());
        after.put("order_id", row.orderId());
        after.put("refund_type", row.refundType());
        after.put("status", row.status());
        after.put("amount_cents", row.amountCents());
        after.put("item_refund_cents", row.itemRefundCents());
        after.put("freight_refund_cents", row.freightRefundCents());
        after.put("reason_code", row.reasonCode());
        after.put("approval_id", row.approvalId());
        securityAuditService.recordStore(row.storeId(), "USER", row.requesterUserId(), source,
                "REFUND", row.id(), "REFUND_REQUESTED", null, after);
    }

    private ValidatedConsumerRequest validateRequest(RefundCreateRequest request) {
        if (request == null) {
            throw RefundSupport.validation("body", "请求体不能为空");
        }
        if (request.refundType() == null
                || !RefundSupport.CONSUMER_REFUND_TYPES.contains(request.refundType())) {
            throw RefundSupport.validation("refund_type", "refund_type 仅支持 REFUND_ONLY/RETURN_REFUND");
        }
        if (request.items() == null || request.items().isEmpty()) {
            throw RefundSupport.validation("items", "items 不能为空");
        }
        for (RefundCreateRequest.RefundItemRequest item : request.items()) {
            if (item == null || item.orderItemId() == null
                    || !RefundSupport.isUuid(item.orderItemId())) {
                throw RefundSupport.validation("items", "items.order_item_id 必须为 UUID");
            }
        }
        if (request.reasonCode() == null
                || !RefundSupport.REASON_CODES.contains(request.reasonCode())) {
            throw RefundSupport.validation("reason_code", "不支持的原因码");
        }
        String reasonText = request.reasonText();
        if (reasonText != null) {
            if (reasonText.length() > 512) {
                throw RefundSupport.validation("reason_text", "reason_text 长度不能超过 512");
            }
            reasonText = reasonText.trim();
            if (reasonText.isEmpty()) {
                reasonText = null;
            }
        }
        return new ValidatedConsumerRequest(request.refundType(), request.items(),
                request.reasonCode(), reasonText);
    }

    private String requestHash(ValidatedConsumerRequest input) {
        Map<String, Object> canonical = new TreeMap<>();
        canonical.put("refund_type", input.refundType());
        List<String> ids = new ArrayList<>();
        for (RefundCreateRequest.RefundItemRequest item : input.items()) {
            ids.add(item.orderItemId());
        }
        canonical.put("items", ids.stream().sorted().toList());
        canonical.put("reason_code", input.reasonCode());
        canonical.put("reason_text", input.reasonText());
        try {
            JsonNode node = objectMapper.valueToTree(canonical);
            return JsonCanonicalizer.sha256Hex(node);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to hash refund request");
        }
    }

    private String toJson(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize approval params");
        }
    }

    private RefundResponse parseReplay(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Stored idempotent response is empty");
        }
        try {
            return objectMapper.readValue(bodyJson, RefundResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to read stored refund response");
        }
    }

    private record ValidatedConsumerRequest(String refundType,
                                            List<RefundCreateRequest.RefundItemRequest> items,
                                            String reasonCode, String reasonText) {
    }

    public record Result(RefundResponse refund, int httpStatus) {
    }
}
