package com.shopops.catalog.service;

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
import com.shopops.authz.StoreAuthzService;
import com.shopops.authz.StoreMembership;
import com.shopops.catalog.dto.OpsProductDetailResponse;
import com.shopops.catalog.dto.ProductDraftSkuRequest;
import com.shopops.catalog.dto.ProductUpdateRequest;
import com.shopops.catalog.repository.CatalogRows.OpsProductRow;
import com.shopops.catalog.repository.CatalogRows.OpsSkuRow;
import com.shopops.catalog.repository.OpsProductRepository;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.StoreContext;
import com.shopops.common.security.StoreContextHolder;
import com.shopops.common.support.OpsSupport;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** CONFIRMATION UPDATE_PRODUCT_DRAFT: executes through OpsProductWriteService update draft logic. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class UpdateProductDraftActionHandler implements ActionHandler {
    private static final Set<String> EDITABLE = Set.of(
            "DRAFT", "PENDING_REVIEW", "APPROVED", "REJECTED", "OFFLINE", "PUBLISH_FAILED");

    private final OpsProductWriteService writeService;
    private final OpsProductService readService;
    private final OpsProductRepository repository;
    private final ProductSnapshotSupport snapshotSupport;
    private final StoreAuthzService authzService;
    private final ObjectMapper objectMapper;

    public UpdateProductDraftActionHandler(OpsProductWriteService writeService,
                                           OpsProductService readService,
                                           OpsProductRepository repository,
                                           ProductSnapshotSupport snapshotSupport,
                                           StoreAuthzService authzService,
                                           ObjectMapper objectMapper) {
        this.writeService = writeService;
        this.readService = readService;
        this.repository = repository;
        this.snapshotSupport = snapshotSupport;
        this.authzService = authzService;
        this.objectMapper = objectMapper;
    }

    @Override
    public String actionType() {
        return "UPDATE_PRODUCT_DRAFT";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        ObjectNode effective = normalize(ctx.rawParams());
        String productId = effective.get("product_id").asText();
        OpsProductRow product = lockProduct(productId, ctx.storeId(), ctx.requesterUserId());
        ensureEditable(product);
        JsonNode content = effective.get("content");
        if (content != null && content.has("category_id") && content.get("category_id").isTextual()
                && !product.categoryId().equals(content.get("category_id").asText())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "草稿编辑暂不支持修改 category_id",
                    Map.of("field", "params.content.category_id"));
        }
        JsonNode expected = effective.get("expected_version");
        if (expected != null && expected.isIntegralNumber()
                && expected.asLong() != product.version()) {
            throw new ApiException(ErrorCode.PRODUCT_VERSION_CONFLICT, "商品版本不一致",
                    Map.of("expected_version", expected.asLong(),
                            "current_version", product.version()));
        }
        effective.put("expected_version", product.version());
        validateSkuInput(effective, product);
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "更新商品草稿 " + product.spuCode() + "："
                + effective.get("change_summary").asText();
        if (summary.length() > 512) {
            summary = summary.substring(0, 512);
        }
        return new PreHookResult(effective, product.id(), product.version(), summary,
                ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        ObjectNode params = normalize(ctx.params());
        OpsProductRow product = repository.findProductByIdForUpdate(
                params.get("product_id").asText()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "商品不存在"));
        ensureSameStore(product, ctx.storeId());
        ensureEditable(product);
        long expected = params.get("expected_version").asLong();
        if (product.version() != expected
                || (ctx.expectedBizVersion() != null && product.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "商品版本已变化");
        }
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        ObjectNode params = normalize(ctx.params());
        String productId = params.get("product_id").asText();
        OpsProductRow product = repository.findProductByIdForUpdate(productId).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "商品不存在"));
        if (!ctx.storeId().equals(product.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "商品不属于当前店铺");
        }
        if (!EDITABLE.contains(product.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "当前商品状态不可编辑");
        }
        long expected = params.get("expected_version").asLong();
        if (product.version() != expected
                || (ctx.expectedBizVersion() != null && product.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "商品版本已变化");
        }
        ProductUpdateRequest request = buildRequest(params, product, expected);
        StoreContext previous = StoreContextHolder.get();
        try {
            StoreContextHolder.set(writeContext(ctx.requesterUserId(), ctx.storeId()));
            OpsProductDetailResponse detail = writeService.updateFromApproval(productId, request);
            return new ActionExecutionResult(result(detail));
        } catch (ApiException ex) {
            throw ActionExecutionException.fromApi(ex);
        } finally {
            if (previous == null) {
                StoreContextHolder.clear();
            } else {
                StoreContextHolder.set(previous);
            }
        }
    }

    private ObjectNode normalize(JsonNode raw) {
        if (raw == null || !raw.isObject()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "params 必须为对象");
        }
        JsonNode productNode = raw.get("product_id");
        if (productNode == null || !productNode.isTextual()
                || !OpsSupport.isUuid(productNode.asText())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "product_id 必须为 UUID",
                    Map.of("field", "params.product_id"));
        }
        JsonNode changeSummary = raw.get("change_summary");
        if (changeSummary == null || !changeSummary.isTextual()
                || changeSummary.asText().trim().isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "change_summary 不能为空",
                    Map.of("field", "params.change_summary"));
        }
        String summary = changeSummary.asText().trim();
        if (summary.length() > 512) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "change_summary 长度不能超过 512",
                    Map.of("field", "params.change_summary"));
        }
        ObjectNode effective = objectMapper.createObjectNode();
        effective.put("product_id", productNode.asText());
        if (raw.has("expected_version")) {
            JsonNode expected = raw.get("expected_version");
            if (expected == null || !expected.isIntegralNumber() || expected.asLong() < 0) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "expected_version 非法",
                        Map.of("field", "params.expected_version"));
            }
            effective.put("expected_version", expected.asLong());
        }
        if (raw.has("content")) {
            JsonNode content = raw.get("content");
            if (content == null || !content.isObject()) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "content 必须为对象",
                        Map.of("field", "params.content"));
            }
            validateContent(content);
            effective.set("content", content.deepCopy());
        }
        if (raw.has("skus")) {
            JsonNode skus = raw.get("skus");
            if (skus == null || !skus.isArray()) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "skus 必须为数组",
                        Map.of("field", "params.skus"));
            }
            for (JsonNode sku : skus) {
                if (sku == null || !sku.isObject()) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "skus 元素必须为对象",
                            Map.of("field", "params.skus"));
                }
            }
            effective.set("skus", skus.deepCopy());
        }
        effective.put("change_summary", summary);
        return effective;
    }

    private void validateContent(JsonNode content) {
        for (String field : List.of("title", "brand", "description")) {
            if (content.has(field) && !content.get(field).isNull()
                    && !content.get(field).isTextual()) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 必须为字符串",
                        Map.of("field", "params.content." + field));
            }
        }
        for (String field : List.of("selling_points", "images")) {
            if (content.has(field) && !content.get(field).isNull()) {
                if (!content.get(field).isArray()) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 必须为数组",
                            Map.of("field", "params.content." + field));
                }
                for (JsonNode item : content.get(field)) {
                    if (!item.isTextual()) {
                        throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 元素必须为字符串",
                                Map.of("field", "params.content." + field));
                    }
                }
            }
        }
    }

    private void validateSkuInput(ObjectNode effective, OpsProductRow product) {
        if (!effective.has("skus")) {
            return;
        }
        for (JsonNode sku : effective.get("skus")) {
            String skuId = text(sku, "sku_id");
            OpsSkuRow existing = null;
            if (skuId != null) {
                if (!OpsSupport.isUuid(skuId)) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "sku_id 必须为 UUID",
                            Map.of("field", "params.skus.sku_id"));
                }
                existing = repository.findSkuById(skuId).orElse(null);
                if (existing == null || !product.id().equals(existing.productId())
                        || !product.storeId().equals(existing.storeId())) {
                    throw new ApiException(ErrorCode.NOT_FOUND, "SKU 不存在",
                            Map.of("field", "params.skus.sku_id"));
                }
            }
            String skuCode = text(sku, "sku_code");
            if ((skuCode == null || skuCode.isBlank()) && existing == null) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "新 SKU 需要 sku_code",
                        Map.of("field", "params.skus.sku_code"));
            }
            if (sku.has("price_cents") && (!sku.get("price_cents").isIntegralNumber()
                    || sku.get("price_cents").asLong() < 0)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "price_cents 非法",
                        Map.of("field", "params.skus.price_cents"));
            }
            if (sku.has("cost_cents") && (!sku.get("cost_cents").isIntegralNumber()
                    || sku.get("cost_cents").asLong() < 0)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "cost_cents 非法",
                        Map.of("field", "params.skus.cost_cents"));
            }
            if (sku.has("spec") && !sku.get("spec").isNull() && !sku.get("spec").isObject()) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "spec 必须为对象",
                        Map.of("field", "params.skus.spec"));
            }
            if (sku.has("status")) {
                String status = text(sku, "status");
                if (!"ACTIVE".equals(status) && !"INACTIVE".equals(status)) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "status 非法",
                            Map.of("field", "params.skus.status"));
                }
            }
        }
    }

    private ProductUpdateRequest buildRequest(ObjectNode params, OpsProductRow product,
                                              long expectedVersion) {
        JsonNode content = params.get("content");
        String title = null;
        String brand = null;
        String description = null;
        List<String> sellingPoints = null;
        List<String> images = null;
        if (content != null && content.isObject()) {
            if (content.has("title")) {
                title = content.get("title").isNull() ? null : content.get("title").asText();
            }
            if (content.has("brand")) {
                brand = content.get("brand").isNull() ? null : content.get("brand").asText();
            }
            if (content.has("description")) {
                description = content.get("description").isNull() ? null
                        : content.get("description").asText();
            }
            if (content.has("selling_points")) {
                sellingPoints = content.get("selling_points").isNull() ? null
                        : strings(content.get("selling_points"));
            }
            if (content.has("images")) {
                images = content.get("images").isNull() ? null : strings(content.get("images"));
            }
        }
        List<ProductDraftSkuRequest> skus = null;
        if (params.has("skus")) {
            skus = new ArrayList<>();
            for (JsonNode sku : params.get("skus")) {
                String skuId = text(sku, "sku_id");
                OpsSkuRow existing = skuId == null ? null
                        : repository.findSkuById(skuId).orElse(null);
                if (existing != null && !product.id().equals(existing.productId())) {
                    throw new ApiException(ErrorCode.NOT_FOUND, "SKU 不存在",
                            Map.of("field", "params.skus.sku_id"));
                }
                String skuCode = text(sku, "sku_code");
                if (skuCode == null && existing != null) {
                    skuCode = existing.skuCode();
                }
                Long price = sku.has("price_cents") ? sku.get("price_cents").asLong()
                        : (existing == null ? null : existing.priceCents());
                Long cost = sku.has("cost_cents") ? sku.get("cost_cents").asLong()
                        : (existing == null ? null : existing.costCents());
                JsonNode spec;
                if (sku.has("spec")) {
                    spec = sku.get("spec").isNull() ? null : sku.get("spec").deepCopy();
                } else {
                    spec = existing == null ? null : snapshotSupport.readObject(existing.specJson());
                }
                Boolean active = null;
                if (sku.has("status")) {
                    active = "ACTIVE".equals(text(sku, "status"));
                }
                if (skuCode == null || price == null || cost == null) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR,
                            "SKU 需要 sku_code、price_cents、cost_cents",
                            Map.of("field", "params.skus"));
                }
                skus.add(new ProductDraftSkuRequest(skuId, skuCode, spec, price, cost, active));
            }
        }
        return new ProductUpdateRequest(title, brand, description, sellingPoints, images, skus,
                expectedVersion);
    }

    private OpsProductRow lockProduct(String productId, String storeId, String userId) {
        OpsProductRow product = repository.findProductByIdForUpdate(productId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "商品不存在"));
        ensureSameStore(product, storeId, userId);
        if (product.deletedAt() != null || "DELETED".equals(product.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "商品已删除");
        }
        return product;
    }

    private void ensureSameStore(OpsProductRow product, String storeId) {
        if (!storeId.equals(product.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "商品不属于当前店铺");
        }
    }

    private void ensureSameStore(OpsProductRow product, String storeId, String userId) {
        if (!storeId.equals(product.storeId())) {
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS,
                    ErrorCode.CROSS_STORE_ACCESS.description());
        }
    }

    private void ensureEditable(OpsProductRow product) {
        if (!EDITABLE.contains(product.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "当前商品状态不可编辑",
                    Map.of("status", product.status()));
        }
    }

    private StoreContext writeContext(String userId, String storeId) {
        StoreMembership membership = authzService.findActiveMembership(userId, storeId)
                .orElseThrow(() -> new ActionExecutionException("FORBIDDEN", false,
                        "申请人不是店铺 ACTIVE 成员"));
        return new StoreContext(userId, storeId, membership.role(), "NONE");
    }

    private ObjectNode result(OpsProductDetailResponse detail) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("product_id", detail.id());
        result.put("status", detail.status());
        result.put("version_no", detail.currentVersionNo());
        result.put("version", detail.version());
        result.put("sku_count", detail.skus() == null ? 0 : detail.skus().size());
        return result;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        for (JsonNode item : array) {
            values.add(item.asText());
        }
        return values;
    }
}
