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
import com.shopops.catalog.repository.CatalogRows.OpsSkuRow;
import com.shopops.catalog.service.ProductComplianceService.Evaluation;
import com.shopops.catalog.service.ProductSnapshotSupport.SkuSubject;
import com.shopops.catalog.service.ProductSnapshotSupport.Subject;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Production UPDATE_PRODUCT_PRICE handler (D25): online price update -> new PRICE_CHANGE version. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class UpdateProductPriceActionHandler implements ActionHandler {
    private final CatalogActionSupport support;

    public UpdateProductPriceActionHandler(CatalogActionSupport support) {
        this.support = support;
    }

    @Override
    public String actionType() {
        return "UPDATE_PRODUCT_PRICE";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        RawPriceParams raw = parseRawParams(ctx.rawParams());
        OpsProductRow product = support.lockProduct(raw.productId(), ctx.storeId(),
                ctx.requesterUserId());
        if (!"ONLINE".equals(product.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "仅已上架商品可提交改价审批",
                    Map.of("status", product.status()));
        }
        List<OpsSkuRow> skus = support.repository().listOpsSkus(ctx.storeId(), raw.productId());
        validateSkuMapping(skus, raw.skuPrices());
        Subject prospective = prospective(product, skus, raw.skuPrices());
        Evaluation evaluation = support.compliance().evaluate(ctx.storeId(), prospective, ctx.now());
        if (!"PASS".equals(evaluation.status())) {
            throw new ApiException(ErrorCode.PRODUCT_COMPLIANCE_FAILED, "改价后合规检查未通过",
                    Map.of("issues", evaluation.issues()));
        }
        ObjectNode effective = effective(raw, product);
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "商品改价 " + product.spuCode();
        return new PreHookResult(effective, product.id(), product.version(), summary,
                ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        PriceParams params = parseParams(ctx.params());
        OpsProductRow product = support.lockProduct(params.productId(), ctx.storeId(),
                ctx.actorUserId());
        if (!"ONLINE".equals(product.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "仅已上架商品可改价");
        }
        if (ctx.expectedBizVersion() == null || product.version() != ctx.expectedBizVersion()
                || product.currentVersionNo() != params.versionNo()) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "商品版本已变化");
        }
        List<OpsSkuRow> skus = support.repository().listOpsSkus(ctx.storeId(), params.productId());
        validateSkuMapping(skus, params.skuPrices());
        Evaluation evaluation = support.compliance().evaluate(ctx.storeId(),
                prospective(product, skus, params.skuPrices()), ctx.now());
        if (!"PASS".equals(evaluation.status())) {
            throw new ActionExecutionException("PRODUCT_COMPLIANCE_FAILED", false, "改价后合规检查未通过");
        }
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        PriceParams params = parseParams(ctx.params());
        LocalDateTime now = ctx.now();
        OpsProductRow product = support.repository().findProductByIdForUpdate(params.productId())
                .orElseThrow(() -> new ActionExecutionException("STATE_CONFLICT", false, "商品不存在"));
        if (!ctx.storeId().equals(product.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "商品与审批店铺不匹配");
        }
        if (!"ONLINE".equals(product.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "仅已上架商品可改价");
        }
        if (product.version() != params.expectedVersion()
                || product.currentVersionNo() != params.versionNo()) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "商品版本已变化");
        }
        List<OpsSkuRow> skus = support.repository().listOpsSkus(ctx.storeId(), params.productId());
        validateSkuMapping(skus, params.skuPrices());
        Subject prospective = prospective(product, skus, params.skuPrices());
        Evaluation evaluation = support.compliance().evaluate(ctx.storeId(), prospective, now);
        if (!"PASS".equals(evaluation.status())) {
            throw new ActionExecutionException("PRODUCT_COMPLIANCE_FAILED", false, "改价后合规检查未通过");
        }
        for (Map.Entry<String, Long> entry : params.skuPrices().entrySet()) {
            OpsSkuRow sku = support.repository().findSkuByIdForUpdate(entry.getKey()).orElseThrow(() ->
                    new ActionExecutionException("STATE_CONFLICT", false, "SKU 不存在"));
            if (!params.productId().equals(sku.productId())
                    || !ctx.storeId().equals(sku.storeId()) || sku.deletedAt() != null) {
                throw new ActionExecutionException("STATE_CONFLICT", false, "SKU 不属于当前商品");
            }
            int updated = support.repository().updateSkuPrice(sku.id(), sku.version(),
                    entry.getValue(), now);
            if (updated != 1) {
                throw new ActionExecutionException("VERSION_CONFLICT", false, "SKU 版本已变化");
            }
        }
        int newVersionNo = product.currentVersionNo() + 1;
        int updated = support.repository().updateProduct(product.id(), product.version(),
                product.title(), product.brand(), product.description(), product.sellingPointsJson(),
                product.imagesJson(), "ONLINE", newVersionNo, evaluation.status(),
                ctx.actorUserId(), now);
        if (updated != 1) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "商品状态并发冲突");
        }
        support.compliance().record(product.storeId(), product.id(), newVersionNo, evaluation,
                ctx.actorUserId(), CatalogActionSupport.SOURCE, now, false);
        support.appendVersion(product, newVersionNo, support.snapshotJson(prospective),
                support.complianceJson(evaluation), ctx.actorUserId(), "PRICE_CHANGE", now);
        Map<String, Object> doubleCheck = new LinkedHashMap<>();
        doubleCheck.put("sku_count", params.skuPrices().size());
        support.auditProduct(product.storeId(), product.id(), ctx.actorUserId(),
                "PRODUCT_PRICE_UPDATED", "ONLINE", "ONLINE", newVersionNo,
                "changed_skus=" + params.skuPrices().keySet(), now);
        ObjectNode result = support.mapper().createObjectNode();
        result.put("product_id", product.id());
        result.put("status", "ONLINE");
        result.put("version_no", newVersionNo);
        ObjectNode pricesNode = result.putObject("sku_prices");
        for (Map.Entry<String, Long> entry : params.skuPrices().entrySet()) {
            pricesNode.put(entry.getKey(), entry.getValue());
        }
        return new ActionExecutionResult(result);
    }

    private Subject prospective(OpsProductRow product, List<OpsSkuRow> skus,
                                Map<String, Long> skuPrices) {
        List<SkuSubject> updated = new ArrayList<>();
        for (OpsSkuRow sku : skus) {
            Long price = skuPrices.get(sku.id());
            updated.add(new SkuSubject(sku.id(), sku.skuCode(),
                    support.snapshots().readObject(sku.specJson()),
                    price == null ? sku.priceCents() : price, sku.costCents(), sku.status()));
        }
        return new Subject(product.id(), product.storeId(), product.spuCode(), product.categoryId(),
                product.title(), product.brand(), product.description(),
                support.snapshots().readArray(product.sellingPointsJson()),
                support.snapshots().readArray(product.imagesJson()), List.copyOf(updated));
    }

    private void validateSkuMapping(List<OpsSkuRow> skus, Map<String, Long> skuPrices) {
        Map<String, OpsSkuRow> byId = new LinkedHashMap<>();
        for (OpsSkuRow sku : skus) {
            byId.put(sku.id(), sku);
        }
        for (String skuId : skuPrices.keySet()) {
            if (!byId.containsKey(skuId)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "SKU 不属于当前商品",
                        Map.of("field", "sku_prices." + skuId));
            }
        }
    }

    private ObjectNode effective(RawPriceParams raw, OpsProductRow product) {
        ObjectNode node = support.mapper().createObjectNode();
        node.put("product_id", raw.productId());
        ObjectNode prices = node.putObject("sku_prices");
        for (Map.Entry<String, Long> entry : raw.skuPrices().entrySet()) {
            prices.put(entry.getKey(), entry.getValue());
        }
        node.put("expected_version", product.version());
        node.put("version_no", product.currentVersionNo());
        return node;
    }

    private static RawPriceParams parseRawParams(JsonNode params) {
        String productId = CatalogActionSupport.text(params, "product_id");
        if (productId == null || !CatalogActionSupport.isUuid(productId)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "product_id 必须为 UUID",
                    Map.of("field", "product_id"));
        }
        JsonNode pricesNode = params == null ? null : params.get("sku_prices");
        if (pricesNode == null || !pricesNode.isObject() || pricesNode.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "sku_prices 必须为非空对象",
                    Map.of("field", "sku_prices"));
        }
        Map<String, Long> prices = new TreeMap<>();
        java.util.Iterator<Map.Entry<String, JsonNode>> fields = pricesNode.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            if (!CatalogActionSupport.isUuid(entry.getKey())) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "sku_id 必须为 UUID",
                        Map.of("field", "sku_prices"));
            }
            if (!entry.getValue().isIntegralNumber() || entry.getValue().asLong() < 0) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "new_price_cents 必须为非负整数",
                        Map.of("field", "sku_prices." + entry.getKey()));
            }
            prices.put(entry.getKey(), entry.getValue().asLong());
        }
        return new RawPriceParams(productId, prices);
    }

    private static PriceParams parseParams(JsonNode params) {
        RawPriceParams raw = parseRawParams(params);
        JsonNode expected = params.get("expected_version");
        JsonNode version = params.get("version_no");
        if (expected == null || !expected.isIntegralNumber() || expected.asLong() < 0
                || version == null || !version.isIntegralNumber() || version.asInt() < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "商品版本参数非法");
        }
        return new PriceParams(raw.productId(), raw.skuPrices(), expected.asLong(),
                version.asInt());
    }

    private record RawPriceParams(String productId, Map<String, Long> skuPrices) {
    }

    private record PriceParams(String productId, Map<String, Long> skuPrices, long expectedVersion,
                               int versionNo) {
    }
}
