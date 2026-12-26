package com.shopops.inventory.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.error.UnprocessableValidationException;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.common.json.JsonCanonicalizer;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.trace.TraceContext;
import com.shopops.common.trace.TraceContextHolder;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.inventory.dto.PurchaseOrderResponse;
import com.shopops.inventory.dto.PurchaseReceiptRequest;
import com.shopops.inventory.repository.InventoryRepository;
import com.shopops.inventory.repository.InventoryRows.InventoryRow;
import com.shopops.inventory.repository.InventoryRows.PurchaseOrderRow;
import com.shopops.inventory.repository.PurchaseOrderRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** T14 purchase order list and idempotent receipt confirmation. */
@Service
public class PurchaseOrderService {
    private static final String SOURCE_OPS_API = InventorySupport.SOURCE_OPS_API;

    private final PurchaseOrderRepository purchaseOrderRepository;
    private final InventoryRepository inventoryRepository;
    private final InventoryAlertService alertService;
    private final InventorySupport support;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public PurchaseOrderService(PurchaseOrderRepository purchaseOrderRepository,
                                InventoryRepository inventoryRepository,
                                InventoryAlertService alertService,
                                InventorySupport support,
                                HttpIdempotencyCoordinator idempotencyCoordinator,
                                SecurityAuditService securityAuditService,
                                OutboxEventService outboxEventService,
                                ObjectMapper objectMapper,
                                PlatformTransactionManager transactionManager) {
        this.purchaseOrderRepository = purchaseOrderRepository;
        this.inventoryRepository = inventoryRepository;
        this.alertService = alertService;
        this.support = support;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public PageResult<PurchaseOrderResponse> listPurchaseOrders(String userId, String storeId,
                                                                String status, String skuId,
                                                                Integer page, Integer pageSize,
                                                                String sort) {
        support.requireRead(userId, storeId);
        InventorySupport.requireEnum(status, "status", InventorySupport.PURCHASE_STATUSES, true);
        String normalizedSku = InventorySupport.optionalUuid(skuId, "sku_id");
        PageQuery query = InventorySupport.validatePage(page, pageSize);
        String sortValue = InventorySupport.validateSort(sort);
        String statusValue = status == null || status.isBlank() ? null : status.trim();
        long total = purchaseOrderRepository.count(storeId, statusValue, normalizedSku);
        List<PurchaseOrderResponse> items = purchaseOrderRepository
                .list(storeId, statusValue, normalizedSku, sortValue, query.pageSize(),
                        query.offset()).stream()
                .map(PurchaseOrderService::toResponse)
                .toList();
        return PageResult.of(items, total, query);
    }

    public PurchaseOrderResponse confirmReceipt(String userId, String storeId, String purchaseOrderId,
                                                String idempotencyKey,
                                                PurchaseReceiptRequest request) {
        support.requireWriteRole(userId, storeId);
        InventorySupport.requireUuidPath(purchaseOrderId, "采购单不存在");
        if (request == null || request.quantity() == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "quantity 不能为空",
                    Map.of("field", "quantity"));
        }
        int quantity = request.quantity();
        if (quantity < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "quantity 必须大于等于 1",
                    Map.of("field", "quantity"));
        }
        String rawNote = request.note();
        if (rawNote != null && rawNote.length() > 512) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "note 长度不能超过 512",
                    Map.of("field", "note"));
        }
        String note = rawNote == null || rawNote.trim().isEmpty() ? null : rawNote.trim();
        String scope = "POST:/api/ops/purchase-orders/" + purchaseOrderId + "/receipts:" + userId;
        String hash = requestHash(quantity, note);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                storeId, scope, idempotencyKey, hash, "PURCHASE_ORDER");
        if (claim.replay()) {
            return parseReplay(claim.responseBodyJson());
        }
        try {
            PurchaseOrderResponse response = transactionTemplate.execute(tx ->
                    confirmReceiptInTx(userId, storeId, purchaseOrderId, idempotencyKey, quantity,
                            note, scope));
            if (response == null) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR, "采购到货确认失败");
            }
            return response;
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private PurchaseOrderResponse confirmReceiptInTx(String userId, String storeId,
                                                     String purchaseOrderId, String idempotencyKey,
                                                     int quantity, String note, String scope) {
        PurchaseOrderRow snapshot = purchaseOrderRepository.findById(purchaseOrderId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "采购单不存在"));
        if (!storeId.equals(snapshot.storeId())) {
            support.crossStore(userId, snapshot.storeId(), "purchase_order_belongs_to_other_store",
                    "/api/ops/purchase-orders/" + purchaseOrderId + "/receipts");
        }
        PurchaseOrderRow order = purchaseOrderRepository.findByIdForUpdate(purchaseOrderId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "采购单不存在"));
        if (!storeId.equals(order.storeId())) {
            support.crossStore(userId, order.storeId(), "purchase_order_belongs_to_other_store",
                    "/api/ops/purchase-orders/" + purchaseOrderId + "/receipts");
        }
        if (!"ORDERED".equals(order.status()) && !"PARTIALLY_RECEIVED".equals(order.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "当前采购单状态不可确认到货",
                    Map.of("status", order.status()));
        }
        int remaining = order.quantity() - order.receivedQuantity();
        if (quantity > remaining) {
            throw new UnprocessableValidationException("到货数量超过剩余未到数量",
                    Map.of("field", "quantity", "quantity", quantity, "remaining", remaining));
        }
        InventoryRow inventory = inventoryRepository.findBySkuForUpdate(storeId, order.skuId())
                .orElseThrow(() -> new ApiException(ErrorCode.INVENTORY_INCONSISTENT,
                        "SKU 库存记录不存在", Map.of("sku_id", order.skuId())));
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (!storeId.equals(inventory.storeId()) || !order.skuId().equals(inventory.skuId())) {
            throw new ApiException(ErrorCode.INVENTORY_INCONSISTENT, "库存与采购单不匹配");
        }
        int invUpdated = inventoryRepository.changeOnHand(inventory.id(), inventory.version(),
                quantity, now);
        if (invUpdated != 1) {
            throw new ApiException(ErrorCode.VERSION_CONFLICT, "库存版本并发冲突");
        }
        long newOnHand = inventory.onHand() + quantity;
        long newReserved = inventory.reserved();
        long newLocked = inventory.locked();
        long newAvailable = newOnHand - newReserved - newLocked;
        Map<String, Object> beforeState = inventoryState(inventory.onHand(), inventory.reserved(),
                inventory.locked());
        Map<String, Object> afterState = inventoryState(newOnHand, newReserved, newLocked);
        inventoryRepository.insertLog(UuidV7.nextString(), storeId, order.skuId(),
                "PURCHASE_RECEIPT", quantity, 0L, 0L, toJson(beforeState), toJson(afterState),
                "PURCHASE_ORDER", order.id(), userId, SOURCE_OPS_API, currentTraceId(), now);
        String receiptId = UuidV7.nextString();
        try {
            purchaseOrderRepository.insertReceipt(receiptId, storeId, order.id(), quantity,
                    userId, now, idempotencyKey, note);
        } catch (DataIntegrityViolationException ex) {
            throw new ApiException(ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Idempotency-Key 已用于其他采购到货确认",
                    Map.of("field", "Idempotency-Key"));
        }
        int newReceived = order.receivedQuantity() + quantity;
        String newStatus = newReceived == order.quantity() ? "RECEIVED" : "PARTIALLY_RECEIVED";
        int poUpdated = purchaseOrderRepository.updateReceipt(order.id(), order.version(),
                newReceived, newStatus, now);
        if (poUpdated != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "采购单状态并发冲突");
        }
        Map<String, Object> beforeAudit = new LinkedHashMap<>();
        beforeAudit.put("status", order.status());
        beforeAudit.put("received_quantity", order.receivedQuantity());
        Map<String, Object> afterAudit = new LinkedHashMap<>();
        afterAudit.put("purchase_order_id", order.id());
        afterAudit.put("sku_id", order.skuId());
        afterAudit.put("status", newStatus);
        afterAudit.put("quantity", quantity);
        afterAudit.put("received_quantity", newReceived);
        afterAudit.put("inventory_on_hand", newOnHand);
        afterAudit.put("inventory_available", newAvailable);
        afterAudit.put("receipt_id", receiptId);
        securityAuditService.recordStore(storeId, "USER", userId, SOURCE_OPS_API,
                "PURCHASE_ORDER", order.id(), "PURCHASE_ORDER_RECEIPT_CONFIRMED", beforeAudit,
                afterAudit);
        Map<String, Object> receivedPayload = new LinkedHashMap<>();
        receivedPayload.put("purchase_order_id", order.id());
        receivedPayload.put("sku_id", order.skuId());
        receivedPayload.put("quantity", quantity);
        receivedPayload.put("received_quantity", newReceived);
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "purchase_order.received", storeId, "PURCHASE_ORDER", order.id(),
                order.version() + 1, receivedPayload, null));
        Map<String, Object> inventoryPayload = new LinkedHashMap<>();
        inventoryPayload.put("sku_id", order.skuId());
        inventoryPayload.put("change_type", "PURCHASE_RECEIPT");
        inventoryPayload.put("on_hand", newOnHand);
        inventoryPayload.put("reserved", newReserved);
        inventoryPayload.put("locked", newLocked);
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "inventory.changed", storeId, "INVENTORY", inventory.id(), inventory.version() + 1,
                inventoryPayload, null));
        alertService.refreshSku(storeId, order.skuId(), now);
        PurchaseOrderRow updated = purchaseOrderRepository.findById(order.id()).orElse(order);
        PurchaseOrderResponse response = toResponse(updated);
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 201, response,
                "PURCHASE_ORDER", order.id());
        return response;
    }

    private PurchaseOrderResponse parseReplay(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Stored idempotent response is empty");
        }
        try {
            return objectMapper.readValue(bodyJson, PurchaseOrderResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to read stored purchase order response");
        }
    }

    private String requestHash(int quantity, String note) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("quantity", quantity);
        if (note == null) {
            node.putNull("note");
        } else {
            node.put("note", note);
        }
        return JsonCanonicalizer.sha256Hex(node);
    }

    private static Map<String, Object> inventoryState(long onHand, long reserved, long locked) {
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

    private static String currentTraceId() {
        return TraceContextHolder.current().map(TraceContext::traceId).orElse(null);
    }

    public static PurchaseOrderResponse toResponse(PurchaseOrderRow row) {
        return new PurchaseOrderResponse(row.id(), row.storeId(), row.skuId(), row.quantity(),
                row.receivedQuantity(), row.status(), row.approvalId(), row.supplier(),
                row.expectedAt(), row.version(), row.createdAt(), row.skuCode(), row.productTitle());
    }
}
