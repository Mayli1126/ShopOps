package com.shopops.aftersales.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.aftersales.repository.ReshipmentRepository;
import com.shopops.aftersales.repository.ReshipmentRepository.ReshipmentItemRow;
import com.shopops.aftersales.repository.ReshipmentRepository.ReshipmentRow;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.support.OpsSupport;
import com.shopops.inventory.repository.InventoryRepository;
import com.shopops.inventory.repository.InventoryRows.InventoryRow;
import com.shopops.logistics.repository.LogisticsRepository;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderItemRow;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** APPROVAL RESHIP_ORDER: phase 1 validates and deducts on_hand, writes RESHIP_DEDUCT log,
 * creates reshipment/reshipment_items and a new RESHIP logistics row without changing order status. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class ReshipOrderActionHandler implements ActionHandler {
    private static final Set<String> RESHIP_STATUSES = Set.of("SHIPPED", "DELIVERED", "COMPLETED");
    private static final String SOURCE = "APPROVAL_WORKER";

    private final OrderRepository orderRepository;
    private final InventoryRepository inventoryRepository;
    private final ReshipmentRepository reshipmentRepository;
    private final LogisticsRepository logisticsRepository;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final ObjectMapper objectMapper;

    public ReshipOrderActionHandler(OrderRepository orderRepository,
                                    InventoryRepository inventoryRepository,
                                    ReshipmentRepository reshipmentRepository,
                                    LogisticsRepository logisticsRepository,
                                    SecurityAuditService securityAuditService,
                                    OutboxEventService outboxEventService,
                                    ObjectMapper objectMapper) {
        this.orderRepository = orderRepository;
        this.inventoryRepository = inventoryRepository;
        this.reshipmentRepository = reshipmentRepository;
        this.logisticsRepository = logisticsRepository;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.objectMapper = objectMapper;
    }

    @Override
    public String actionType() {
        return "RESHIP_ORDER";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        Effective effective = parseRaw(ctx.rawParams());
        OrderRow order = orderRepository.findById(effective.orderId()).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
        if (!ctx.storeId().equals(order.storeId())) {
            securityAuditService.recordAccessDenied(order.storeId(), ctx.requesterUserId(),
                    SecurityAuditService.SOURCE_OPS_API, "CROSS_STORE_ACCESS_DENIED",
                    "order_belongs_to_other_store", "/api/ops/actions");
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS,
                    ErrorCode.CROSS_STORE_ACCESS.description());
        }
        if (!RESHIP_STATUSES.contains(order.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "当前订单状态不允许申请补发",
                    Map.of("status", order.status()));
        }
        validateItemsAgainstOrder(effective.items(), orderRepository.listOrderItems(order.id()),
                ApiException.class);
        ObjectNode effectiveNode = objectMapper.createObjectNode();
        effectiveNode.put("order_id", order.id());
        ArrayNode itemsNode = effectiveNode.putArray("items");
        for (Item item : effective.items()) {
            ObjectNode itemNode = itemsNode.addObject();
            itemNode.put("order_item_id", item.orderItemId());
            itemNode.put("quantity", item.quantity());
        }
        effectiveNode.put("reason", effective.reason());
        effectiveNode.put("expected_order_version", order.version());
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "补发订单 " + order.id();
        return new PreHookResult(effectiveNode, order.id(), order.version(), summary,
                ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        Effective effective = parseEffective(ctx.params());
        OrderRow order = orderRepository.findByIdForUpdate(effective.orderId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "订单不存在"));
        if (!ctx.storeId().equals(order.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "订单不属于当前店铺");
        }
        if (!RESHIP_STATUSES.contains(order.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "当前订单状态不允许补发");
        }
        if (order.version() != effective.expectedOrderVersion()
                || (ctx.expectedBizVersion() != null
                && order.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "订单版本已变化");
        }
        validateItemsAgainstOrder(effective.items(), orderRepository.listOrderItems(order.id()),
                ActionExecutionException.class);
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        Effective effective = parseEffective(ctx.params());
        LocalDateTime now = ctx.now();
        OrderRow order = orderRepository.findByIdForUpdate(effective.orderId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "订单不存在"));
        if (!ctx.storeId().equals(order.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "订单不属于当前店铺");
        }
        if (!RESHIP_STATUSES.contains(order.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "当前订单状态不允许补发");
        }
        if (order.version() != effective.expectedOrderVersion()
                || (ctx.expectedBizVersion() != null
                && order.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "订单版本已变化");
        }
        ReshipmentRow existing = reshipmentRepository.findByApprovalId(ctx.approvalId())
                .orElse(null);
        if (existing != null) {
            return new ActionExecutionResult(existingResult(existing));
        }
        List<OrderItemRow> orderItems = orderRepository.listOrderItems(order.id());
        validateItemsAgainstOrder(effective.items(), orderItems, ActionExecutionException.class);
        Map<String, OrderItemRow> byId = new LinkedHashMap<>();
        for (OrderItemRow row : orderItems) {
            byId.put(row.id(), row);
        }
        Map<String, Integer> quantityBySku = new LinkedHashMap<>();
        for (Item item : effective.items()) {
            OrderItemRow orderItem = byId.get(item.orderItemId());
            int already = reshipmentRepository.sumActiveReshipQuantity(orderItem.id());
            if (already + item.quantity() > orderItem.quantity()) {
                throw new ActionExecutionException("STATE_CONFLICT", false,
                        "补发数量超过订单可补发数量");
            }
            quantityBySku.merge(orderItem.skuId(), item.quantity(), Integer::sum);
        }
        // Validate and lock inventory before any writes.
        Map<String, InventoryRow> inventories = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : quantityBySku.entrySet()) {
            InventoryRow inventory = inventoryRepository
                    .findBySkuForUpdate(ctx.storeId(), entry.getKey()).orElseThrow(() ->
                            new ActionExecutionException("INVENTORY_INSUFFICIENT", false,
                                    "SKU 库存不存在"));
            long available = inventory.onHand() - inventory.reserved() - inventory.locked();
            if (available < entry.getValue()) {
                throw new ActionExecutionException("INVENTORY_INSUFFICIENT", false,
                        "可用库存不足");
            }
            inventories.put(entry.getKey(), inventory);
        }

        String reshipmentId = UuidV7.nextString();
        String logisticsId = UuidV7.nextString();
        String trackingNo = "MOCKTRACK-RESHIP-" + reshipmentId;
        reshipmentRepository.insertReshipment(reshipmentId, ctx.storeId(), order.id(), null,
                ctx.approvalId(), ctx.requesterUserId(), now);
        for (Item item : effective.items()) {
            OrderItemRow orderItem = byId.get(item.orderItemId());
            reshipmentRepository.insertItem(UuidV7.nextString(), ctx.storeId(), reshipmentId,
                    orderItem.id(), orderItem.skuId(), item.quantity(), now);
        }
        List<Map<String, Object>> deductions = new ArrayList<>();
        for (Map.Entry<String, InventoryRow> entry : inventories.entrySet()) {
            InventoryRow inventory = entry.getValue();
            int quantity = quantityBySku.get(entry.getKey());
            int updated = inventoryRepository.changeOnHand(inventory.id(), inventory.version(),
                    -quantity, now);
            if (updated != 1) {
                throw new ActionExecutionException("INVENTORY_INSUFFICIENT", false,
                        "库存扣减并发冲突");
            }
            Map<String, Object> before = inventorySnapshot(inventory.onHand(),
                    inventory.reserved(), inventory.locked());
            Map<String, Object> after = inventorySnapshot(inventory.onHand() - quantity,
                    inventory.reserved(), inventory.locked());
            inventoryRepository.insertLog(UuidV7.nextString(), ctx.storeId(), entry.getKey(),
                    "RESHIP_DEDUCT", -quantity, 0, 0, toJson(before), toJson(after),
                    "RESHIPMENT", reshipmentId, ctx.requesterUserId(), SOURCE, null, now);
            Map<String, Object> deduction = new LinkedHashMap<>();
            deduction.put("sku_id", entry.getKey());
            deduction.put("quantity", quantity);
            deduction.put("on_hand_before", inventory.onHand());
            deduction.put("on_hand_after", inventory.onHand() - quantity);
            deductions.add(deduction);
        }
        reshipmentRepository.insertLogistics(logisticsId, ctx.storeId(), order.id(), reshipmentId,
                trackingNo, "MOCK", "CREATED", null, now);
        logisticsRepository.insertEventWithId(UuidV7.nextString(), ctx.storeId(), logisticsId,
                "CREATED", "补发单创建", now, "reshipment-created:" + logisticsId, now);
        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("reshipment_id", reshipmentId);
        auditAfter.put("order_id", order.id());
        auditAfter.put("approval_id", ctx.approvalId());
        auditAfter.put("status", "CREATED");
        auditAfter.put("logistics_id", logisticsId);
        auditAfter.put("tracking_no", trackingNo);
        auditAfter.put("item_count", effective.items().size());
        auditAfter.put("deductions", deductions);
        securityAuditService.recordStore(ctx.storeId(), "USER", ctx.actorUserId(), SOURCE,
                "RESHIPMENT", reshipmentId, "RESHIP_ORDER_EXECUTED", null, auditAfter);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("logistics_id", logisticsId);
        payload.put("order_id", order.id());
        payload.put("shipment_type", "RESHIP");
        payload.put("reshipment_id", reshipmentId);
        payload.put("status", "CREATED");
        payload.put("event_time", OpsSupport.instant(now));
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "logistics.updated",
                ctx.storeId(), "LOGISTICS", logisticsId, 0L, payload, null));
        ReshipmentRow created = reshipmentRepository.findByApprovalId(ctx.approvalId())
                .orElseThrow(() -> new ActionExecutionException("APPROVAL_EXECUTION_FAILED", false,
                        "补发单创建失败"));
        ObjectNode result = existingResult(created);
        result.put("logistics_id", logisticsId);
        result.put("tracking_no", trackingNo);
        result.put("carrier", "MOCK");
        result.put("item_count", effective.items().size());
        return new ActionExecutionResult(result);
    }

    private ObjectNode existingResult(ReshipmentRow row) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("reshipment_id", row.id());
        result.put("order_id", row.orderId());
        result.put("status", row.status());
        result.put("approval_id", row.approvalId());
        ArrayNode items = result.putArray("items");
        for (ReshipmentItemRow item : reshipmentRepository.listItems(row.id())) {
            ObjectNode node = items.addObject();
            node.put("order_item_id", item.orderItemId());
            node.put("sku_id", item.skuId());
            node.put("quantity", item.quantity());
        }
        return result;
    }

    private <E extends RuntimeException> void validateItemsAgainstOrder(List<Item> items,
                                                                        List<OrderItemRow> orderItems,
                                                                        Class<E> exceptionType) {
        Map<String, OrderItemRow> byId = new LinkedHashMap<>();
        for (OrderItemRow row : orderItems) {
            byId.put(row.id(), row);
        }
        Set<String> seen = new LinkedHashSet<>();
        for (Item item : items) {
            if (!seen.add(item.orderItemId())) {
                throw failure(exceptionType, "STATE_CONFLICT", "订单明细重复");
            }
            OrderItemRow orderItem = byId.get(item.orderItemId());
            if (orderItem == null) {
                throw failure(exceptionType, "STATE_CONFLICT", "订单明细不存在");
            }
            if (item.quantity() > orderItem.quantity()) {
                throw failure(exceptionType, "STATE_CONFLICT", "补发数量超过订单明细数量");
            }
        }
    }

    private <E extends RuntimeException> E failure(Class<E> type, String code, String message) {
        if (type == ActionExecutionException.class) {
            return type.cast(new ActionExecutionException(code, false, message));
        }
        if ("STATE_CONFLICT".equals(code)) {
            return type.cast(new ApiException(ErrorCode.STATE_CONFLICT, message));
        }
        return type.cast(new ApiException(ErrorCode.NOT_FOUND, message));
    }

    private Effective parseRaw(JsonNode raw) {
        if (raw == null || !raw.isObject()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "params 必须为对象");
        }
        String orderId = raw.path("order_id").isTextual() ? raw.path("order_id").asText() : null;
        if (orderId == null || !OpsSupport.isUuid(orderId)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "order_id 必须为 UUID",
                    Map.of("field", "params.order_id"));
        }
        String reason = raw.path("reason").isTextual() ? raw.path("reason").asText().trim() : "";
        if (reason.isEmpty() || reason.length() > 512) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "reason 不能为空且不能超过 512",
                    Map.of("field", "params.reason"));
        }
        JsonNode itemsNode = raw.get("items");
        if (itemsNode == null || !itemsNode.isArray() || itemsNode.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "items 不能为空",
                    Map.of("field", "params.items"));
        }
        List<Item> items = new ArrayList<>();
        for (JsonNode node : itemsNode) {
            if (node == null || !node.isObject()) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "items 元素必须为对象",
                        Map.of("field", "params.items"));
            }
            String orderItemId = node.path("order_item_id").isTextual()
                    ? node.path("order_item_id").asText() : null;
            if (orderItemId == null || !OpsSupport.isUuid(orderItemId)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "order_item_id 必须为 UUID",
                        Map.of("field", "params.items.order_item_id"));
            }
            JsonNode qty = node.get("quantity");
            if (qty == null || !qty.isIntegralNumber() || qty.asInt() < 1) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "quantity 必须为正整数",
                        Map.of("field", "params.items.quantity"));
            }
            items.add(new Item(orderItemId, qty.asInt()));
        }
        return new Effective(orderId, items, reason, null);
    }

    private Effective parseEffective(JsonNode params) {
        Effective raw = parseRaw(params);
        JsonNode expected = params.get("expected_order_version");
        if (expected == null || !expected.isIntegralNumber() || expected.asLong() < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "expected_order_version 非法",
                    Map.of("field", "params.expected_order_version"));
        }
        return new Effective(raw.orderId(), raw.items(), raw.reason(), expected.asLong());
    }

    private Map<String, Object> inventorySnapshot(long onHand, long reserved, long locked) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("on_hand", onHand);
        snapshot.put("reserved", reserved);
        snapshot.put("locked", locked);
        return snapshot;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new ActionExecutionException("APPROVAL_EXECUTION_FAILED", false,
                    "库存流水序列化失败");
        }
    }

    private record Item(String orderItemId, int quantity) {
    }

    private record Effective(String orderId, List<Item> items, String reason,
                             Long expectedOrderVersion) {
    }
}
