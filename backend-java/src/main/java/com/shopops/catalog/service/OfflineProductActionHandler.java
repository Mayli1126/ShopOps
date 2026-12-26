package com.shopops.catalog.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.catalog.repository.CatalogRows.OpsProductRow;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Map;

/** Production OFFLINE_PRODUCT handler (D25): ONLINE -> OFFLINE on approved execution. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class OfflineProductActionHandler implements ActionHandler {
    private final CatalogActionSupport support;

    public OfflineProductActionHandler(CatalogActionSupport support) {
        this.support = support;
    }

    @Override
    public String actionType() {
        return "OFFLINE_PRODUCT";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        String productId = parseProductId(ctx.rawParams());
        OpsProductRow product = support.lockProduct(productId, ctx.storeId(),
                ctx.requesterUserId());
        if (!"ONLINE".equals(product.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "仅已上架商品可提交下架审批",
                    Map.of("status", product.status()));
        }
        ObjectNode effective = support.mapper().createObjectNode();
        effective.put("product_id", product.id());
        effective.put("expected_version", product.version());
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "下架商品 " + product.spuCode();
        return new PreHookResult(effective, product.id(), product.version(), summary,
                ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        Params params = parseParams(ctx.params());
        OpsProductRow product = support.lockProduct(params.productId(), ctx.storeId(),
                ctx.actorUserId());
        if (!"ONLINE".equals(product.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "仅已上架商品可下架");
        }
        if (ctx.expectedBizVersion() == null || product.version() != ctx.expectedBizVersion()) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "商品版本已变化");
        }
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        Params params = parseParams(ctx.params());
        LocalDateTime now = ctx.now();
        OpsProductRow product = support.repository().findProductByIdForUpdate(params.productId())
                .orElseThrow(() -> new ActionExecutionException("STATE_CONFLICT", false, "商品不存在"));
        if (!ctx.storeId().equals(product.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "商品与审批店铺不匹配");
        }
        if (!"ONLINE".equals(product.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "仅已上架商品可下架");
        }
        if (product.version() != params.expectedVersion()) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "商品版本已变化");
        }
        int updated = support.repository().updateProduct(product.id(), product.version(),
                product.title(), product.brand(), product.description(), product.sellingPointsJson(),
                product.imagesJson(), "OFFLINE", null, product.complianceStatus(), ctx.actorUserId(),
                now);
        if (updated != 1) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "商品状态并发冲突");
        }
        support.auditProduct(product.storeId(), product.id(), ctx.actorUserId(), "PRODUCT_OFFLINE",
                "ONLINE", "OFFLINE", product.currentVersionNo(), null, now);
        ObjectNode result = support.mapper().createObjectNode();
        result.put("product_id", product.id());
        result.put("status", "OFFLINE");
        result.put("version_no", product.currentVersionNo());
        return new ActionExecutionResult(result);
    }

    private static String parseProductId(JsonNode params) {
        String productId = CatalogActionSupport.text(params, "product_id");
        if (productId == null || !CatalogActionSupport.isUuid(productId)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "product_id 必须为 UUID",
                    Map.of("field", "product_id"));
        }
        return productId;
    }

    private static Params parseParams(JsonNode params) {
        String productId = parseProductId(params);
        JsonNode expected = params == null ? null : params.get("expected_version");
        if (expected == null || !expected.isIntegralNumber() || expected.asLong() < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "expected_version 非法",
                    Map.of("field", "expected_version"));
        }
        return new Params(productId, expected.asLong());
    }

    private record Params(String productId, long expectedVersion) {
    }
}
