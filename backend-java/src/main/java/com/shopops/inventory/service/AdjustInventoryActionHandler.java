package com.shopops.inventory.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.service.ApprovalSanitizer;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.catalog.repository.CatalogRows.OpsSkuRow;
import com.shopops.catalog.repository.OpsProductRepository;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.trace.TraceContext;
import com.shopops.common.trace.TraceContextHolder;
import com.shopops.inventory.repository.InventoryRepository;
import com.shopops.inventory.repository.InventoryRows.InventoryRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/** T14 ADJUST_INVENTORY: versioned on_hand adjustment with non-negative invariants + ADJUSTMENT log. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class AdjustInventoryActionHandler implements ActionHandler {
    private final InventoryRepository inventoryRepository;
    private final OpsProductRepository productRepository;
    private final InventoryAlertService alertService;
    private final InventorySupport support;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final ApprovalSanitizer sanitizer;
    private final ObjectMapper objectMapper;

    public AdjustInventoryActionHandler(InventoryRepository inventoryRepository,
                                        OpsProductRepository productRepository,
                                        InventoryAlertService alertService,
                                        InventorySupport support,
                                        SecurityAuditService securityAuditService,
                                        OutboxEventService outboxEventService,
                                        ApprovalSanitizer sanitizer,
                                        ObjectMapper objectMapper) {
        this.inventoryRepository = inventoryRepository;
        this.productRepository = productRepository;
        this.alertService = alertService;
        this.support = support;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.sanitizer = sanitizer;
        this.objectMapper = objectMapper;
    }

    @Override
    public String actionType() {
        return "ADJUST_INVENTORY";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        RawParams raw = parseRaw(ctx.rawParams());
        OpsSkuRow sku = productRepository.findSkuById(raw.skuId()).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "SKU 不存在"));
        if (!ctx.storeId().equals(sku.storeId())) {
            support.crossStore(ctx.requesterUserId(), sku.storeId(), "sku_belongs_to_other_store",
                    "/api/ops/actions");
        }
        if (sku.deletedAt() != null) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "SKU 已删除");
        }
        InventoryRow inventory = inventoryRepository.findBySkuForUpdate(ctx.storeId(), raw.skuId())
                .orElseThrow(() -> new ApiException(ErrorCode.INVENTORY_INCONSISTENT,
                        "SKU 库存记录不存在", Map.of("sku_id", raw.skuId())));
        ObjectNode effective = objectMapper.createObjectNode();
        effective.put("sku_id", raw.skuId());
        effective.put("delta", raw.delta());
        effective.put("reason", raw.reason());
        effective.put("expected_inventory_version", inventory.version());
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "调整库存 " + sku.skuCode();
        return new PreHookResult(effective, inventory.id(), inventory.version(), summary,
                ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        Params params = parseEffective(ctx.params());
        OpsSkuRow sku = productRepository.findSkuById(params.skuId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "SKU 不存在"));
        if (!ctx.storeId().equals(sku.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "SKU 不属于当前店铺");
        }
        if (sku.deletedAt() != null) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "SKU 已删除");
        }
        InventoryRow inventory = inventoryRepository.findBySku(ctx.storeId(), params.skuId())
                .orElseThrow(() -> new ActionExecutionException("INVENTORY_INCONSISTENT", false,
                        "库存记录不存在"));
        if (inventory.version() != params.expectedInventoryVersion()
                || (ctx.expectedBizVersion() != null
                && inventory.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "库存版本已变化");
        }
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        Params params = parseEffective(ctx.params());
        LocalDateTime now = ctx.now();
        OpsSkuRow sku = productRepository.findSkuById(params.skuId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "SKU 不存在"));
        if (!ctx.storeId().equals(sku.storeId()) || sku.deletedAt() != null) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "SKU 不可用");
        }
        InventoryRow inventory = inventoryRepository.findBySkuForUpdate(ctx.storeId(),
                params.skuId()).orElseThrow(() -> new ActionExecutionException(
                "INVENTORY_INCONSISTENT", false, "库存记录不存在"));
        if (!ctx.storeId().equals(inventory.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "库存不属于当前店铺");
        }
        if (inventory.version() != params.expectedInventoryVersion()
                || (ctx.expectedBizVersion() != null
                && inventory.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "库存版本已变化");
        }
        long newOnHand = inventory.onHand() + params.delta();
        long newAvailable = newOnHand - inventory.reserved() - inventory.locked();
        if (newOnHand < 0 || newAvailable < 0) {
            throw new ActionExecutionException("INVENTORY_INCONSISTENT", false, "调整后库存不能为负");
        }
        int updated = inventoryRepository.changeOnHand(inventory.id(), inventory.version(),
                params.delta(), now);
        if (updated != 1) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "库存版本并发冲突");
        }
        Map<String, Object> before = inventoryState(inventory.onHand(), inventory.reserved(),
                inventory.locked());
        Map<String, Object> after = inventoryState(newOnHand, inventory.reserved(), inventory.locked());
        inventoryRepository.insertLog(UuidV7.nextString(), ctx.storeId(), params.skuId(),
                "ADJUSTMENT", params.delta(), 0L, 0L, toJson(before), toJson(after),
                "INVENTORY_ADJUSTMENT", ctx.approvalId(), ctx.actorUserId(),
                InventorySupport.SOURCE_APPROVAL_WORKER, currentTraceId(), now);
        Map<String, Object> beforeAudit = new LinkedHashMap<>();
        beforeAudit.put("on_hand", inventory.onHand());
        beforeAudit.put("available", inventory.onHand() - inventory.reserved() - inventory.locked());
        beforeAudit.put("version", inventory.version());
        Map<String, Object> afterAudit = new LinkedHashMap<>();
        afterAudit.put("inventory_id", inventory.id());
        afterAudit.put("sku_id", params.skuId());
        afterAudit.put("on_hand", newOnHand);
        afterAudit.put("available", newAvailable);
        afterAudit.put("delta", params.delta());
        afterAudit.put("reason", sanitizer.sanitizeText(params.reason(), 255));
        afterAudit.put("approval_id", ctx.approvalId());
        afterAudit.put("version", inventory.version() + 1);
        securityAuditService.recordStore(ctx.storeId(), "USER", ctx.actorUserId(),
                InventorySupport.SOURCE_APPROVAL_WORKER, "INVENTORY", inventory.id(),
                "INVENTORY_ADJUSTED", beforeAudit, afterAudit);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sku_id", params.skuId());
        payload.put("change_type", "ADJUSTMENT");
        payload.put("on_hand", newOnHand);
        payload.put("reserved", inventory.reserved());
        payload.put("locked", inventory.locked());
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "inventory.changed", ctx.storeId(), "INVENTORY", inventory.id(),
                inventory.version() + 1, payload, null));
        alertService.refreshSku(ctx.storeId(), params.skuId(), now);
        ObjectNode result = objectMapper.createObjectNode();
        result.put("inventory_id", inventory.id());
        result.put("sku_id", params.skuId());
        result.put("delta", params.delta());
        result.put("on_hand", newOnHand);
        result.put("reserved", inventory.reserved());
        result.put("locked", inventory.locked());
        result.put("available", newAvailable);
        result.put("version", inventory.version() + 1);
        return new ActionExecutionResult(result);
    }

    private RawParams parseRaw(JsonNode params) {
        String skuId = text(params, "sku_id");
        if (skuId == null || !InventorySupport.isUuid(skuId)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "sku_id 必须为 UUID",
                    Map.of("field", "sku_id"));
        }
        JsonNode deltaNode = params == null ? null : params.get("delta");
        if (deltaNode == null || !deltaNode.isIntegralNumber() || !deltaNode.canConvertToInt()
                || deltaNode.asInt() == 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "delta 必须为非零整数",
                    Map.of("field", "delta"));
        }
        String reason = text(params, "reason");
        if (reason == null || reason.trim().isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "reason 不能为空",
                    Map.of("field", "reason"));
        }
        reason = reason.trim();
        if (reason.length() > 255) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "reason 长度不能超过 255",
                    Map.of("field", "reason"));
        }
        return new RawParams(skuId, deltaNode.asInt(), reason);
    }

    private Params parseEffective(JsonNode params) {
        RawParams raw = parseRaw(params);
        JsonNode expected = params.get("expected_inventory_version");
        if (expected == null || !expected.isIntegralNumber() || expected.asLong() < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "expected_inventory_version 非法");
        }
        return new Params(raw.skuId(), raw.delta(), raw.reason(), expected.asLong());
    }

    private static String text(JsonNode params, String field) {
        if (params == null || !params.has(field) || !params.get(field).isTextual()) {
            return null;
        }
        return params.get(field).asText();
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

    private static String currentTraceId() {
        return TraceContextHolder.current().map(TraceContext::traceId).orElse(null);
    }

    private record RawParams(String skuId, int delta, String reason) {
    }

    private record Params(String skuId, int delta, String reason, long expectedInventoryVersion) {
    }
}
