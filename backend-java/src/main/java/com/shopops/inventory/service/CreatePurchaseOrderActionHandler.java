package com.shopops.inventory.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.catalog.repository.CatalogRows.OpsProductRow;
import com.shopops.catalog.repository.CatalogRows.OpsSkuRow;
import com.shopops.catalog.repository.OpsProductRepository;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.inventory.repository.InventoryRows.PurchaseOrderRow;
import com.shopops.inventory.repository.PurchaseOrderRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/** T14 CREATE_PURCHASE_ORDER: validates sku/product versions, creates ORDERED only on execution. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class CreatePurchaseOrderActionHandler implements ActionHandler {
    private final PurchaseOrderRepository purchaseOrderRepository;
    private final OpsProductRepository productRepository;
    private final InventorySupport support;
    private final SecurityAuditService securityAuditService;
    private final ObjectMapper objectMapper;

    public CreatePurchaseOrderActionHandler(PurchaseOrderRepository purchaseOrderRepository,
                                            OpsProductRepository productRepository,
                                            InventorySupport support,
                                            SecurityAuditService securityAuditService,
                                            ObjectMapper objectMapper) {
        this.purchaseOrderRepository = purchaseOrderRepository;
        this.productRepository = productRepository;
        this.support = support;
        this.securityAuditService = securityAuditService;
        this.objectMapper = objectMapper;
    }

    @Override
    public String actionType() {
        return "CREATE_PURCHASE_ORDER";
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
        OpsProductRow product = productRepository.findProductById(sku.productId()).orElseThrow(() ->
                new ApiException(ErrorCode.STATE_CONFLICT, "SKU 所属商品不存在"));
        if (!ctx.storeId().equals(product.storeId())) {
            support.crossStore(ctx.requesterUserId(), product.storeId(),
                    "product_belongs_to_other_store", "/api/ops/actions");
        }
        if (product.deletedAt() != null || "DELETED".equals(product.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "SKU 所属商品已删除");
        }
        ObjectNode effective = objectMapper.createObjectNode();
        effective.put("sku_id", raw.skuId());
        effective.put("quantity", raw.quantity());
        effective.put("supplier", raw.supplier());
        effective.put("expected_at", InventorySupport.instant(raw.expectedAt()));
        effective.put("expected_sku_version", sku.version());
        effective.put("expected_product_version_no", product.currentVersionNo());
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "创建采购单 " + sku.skuCode();
        return new PreHookResult(effective, sku.id(), sku.version(), summary, ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        Params params = parseEffective(ctx.params());
        OpsSkuRow sku = productRepository.findSkuById(params.skuId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "SKU 不存在"));
        if (!ctx.storeId().equals(sku.storeId())) {
            support.crossStore(ctx.actorUserId(), sku.storeId(), "sku_belongs_to_other_store",
                    "/api/ops/approvals/" + ctx.approvalId() + "/approve");
            throw new ActionExecutionException("STATE_CONFLICT", false, "SKU 不属于当前店铺");
        }
        if (sku.deletedAt() != null) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "SKU 已删除");
        }
        OpsProductRow product = productRepository.findProductById(sku.productId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "SKU 所属商品不存在"));
        if (!ctx.storeId().equals(product.storeId())
                || product.deletedAt() != null || "DELETED".equals(product.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "SKU 所属商品不可用");
        }
        if (sku.version() != params.expectedSkuVersion()
                || product.currentVersionNo() != params.expectedProductVersionNo()) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "SKU 或商品版本已变化");
        }
        if (ctx.expectedBizVersion() == null || sku.version() != ctx.expectedBizVersion()) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "SKU 版本已变化");
        }
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        Params params = parseEffective(ctx.params());
        LocalDateTime now = ctx.now();
        OpsSkuRow snapshot = productRepository.findSkuById(params.skuId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "SKU 不存在"));
        if (!ctx.storeId().equals(snapshot.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "SKU 不属于当前店铺");
        }
        OpsProductRow product = productRepository.findProductByIdForUpdate(snapshot.productId())
                .orElseThrow(() -> new ActionExecutionException("STATE_CONFLICT", false,
                        "SKU 所属商品不存在"));
        if (!ctx.storeId().equals(product.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "SKU 所属商品不属于当前店铺");
        }
        if (product.deletedAt() != null || "DELETED".equals(product.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "SKU 所属商品已删除");
        }
        OpsSkuRow sku = productRepository.findSkuByIdForUpdate(params.skuId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "SKU 不存在"));
        if (!product.id().equals(sku.productId()) || !ctx.storeId().equals(sku.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "SKU 与商品不匹配");
        }
        if (sku.deletedAt() != null) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "SKU 已删除");
        }
        if (sku.version() != params.expectedSkuVersion()
                || product.currentVersionNo() != params.expectedProductVersionNo()
                || (ctx.expectedBizVersion() != null && sku.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "SKU 或商品版本已变化");
        }
        PurchaseOrderRow existing = purchaseOrderRepository.findByApprovalId(ctx.approvalId())
                .orElse(null);
        if (existing != null) {
            return new ActionExecutionResult(result(existing));
        }
        String purchaseOrderId = UuidV7.nextString();
        purchaseOrderRepository.insert(purchaseOrderId, ctx.storeId(), sku.id(), params.quantity(),
                ctx.approvalId(), params.supplier(), params.expectedAt(), ctx.requesterUserId(), now);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("purchase_order_id", purchaseOrderId);
        after.put("approval_id", ctx.approvalId());
        after.put("sku_id", sku.id());
        after.put("quantity", params.quantity());
        after.put("received_quantity", 0);
        after.put("status", "ORDERED");
        after.put("supplier", params.supplier());
        securityAuditService.recordStore(ctx.storeId(), "USER", ctx.actorUserId(),
                InventorySupport.SOURCE_APPROVAL_WORKER, "PURCHASE_ORDER", purchaseOrderId,
                "PURCHASE_ORDER_CREATED", null, after);
        PurchaseOrderRow created = purchaseOrderRepository.findById(purchaseOrderId)
                .orElseThrow(() -> new ActionExecutionException("APPROVAL_EXECUTION_FAILED", false,
                        "采购单创建失败"));
        return new ActionExecutionResult(result(created));
    }

    private ObjectNode result(PurchaseOrderRow row) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("purchase_order_id", row.id());
        result.put("sku_id", row.skuId());
        result.put("quantity", row.quantity());
        result.put("received_quantity", row.receivedQuantity());
        result.put("status", row.status());
        result.put("approval_id", row.approvalId());
        return result;
    }

    private RawParams parseRaw(JsonNode params) {
        String skuId = text(params, "sku_id");
        if (skuId == null || !InventorySupport.isUuid(skuId)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "sku_id 必须为 UUID",
                    Map.of("field", "sku_id"));
        }
        JsonNode quantityNode = params == null ? null : params.get("quantity");
        if (quantityNode == null || !quantityNode.isIntegralNumber()
                || !quantityNode.canConvertToInt() || quantityNode.asInt() < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "quantity 必须为正整数",
                    Map.of("field", "quantity"));
        }
        String supplier = text(params, "supplier");
        if (supplier == null || supplier.trim().isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "supplier 不能为空",
                    Map.of("field", "supplier"));
        }
        supplier = supplier.trim();
        if (supplier.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "supplier 长度不能超过 128",
                    Map.of("field", "supplier"));
        }
        String expectedAtRaw = text(params, "expected_at");
        LocalDateTime expectedAt = InventorySupport.parseDateTime(expectedAtRaw, "expected_at");
        return new RawParams(skuId, quantityNode.asInt(), supplier, expectedAt);
    }

    private Params parseEffective(JsonNode params) {
        RawParams raw = parseRaw(params);
        JsonNode skuVersion = params.get("expected_sku_version");
        JsonNode productVersion = params.get("expected_product_version_no");
        if (skuVersion == null || !skuVersion.isIntegralNumber() || skuVersion.asLong() < 0
                || productVersion == null || !productVersion.isIntegralNumber()
                || !productVersion.canConvertToInt() || productVersion.asInt() < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "采购单版本参数非法");
        }
        if (params.has("expected_at")) {
            // expected_at was validated and normalized in parseRaw
            return new Params(raw.skuId(), raw.quantity(), raw.supplier(), raw.expectedAt(),
                    skuVersion.asLong(), productVersion.asInt());
        }
        throw new ApiException(ErrorCode.VALIDATION_ERROR, "expected_at 不能为空",
                Map.of("field", "expected_at"));
    }

    private static String text(JsonNode params, String field) {
        if (params == null || !params.has(field) || !params.get(field).isTextual()) {
            return null;
        }
        return params.get(field).asText();
    }

    private record RawParams(String skuId, int quantity, String supplier, LocalDateTime expectedAt) {
    }

    private record Params(String skuId, int quantity, String supplier, LocalDateTime expectedAt,
                          long expectedSkuVersion, int expectedProductVersionNo) {
    }
}
