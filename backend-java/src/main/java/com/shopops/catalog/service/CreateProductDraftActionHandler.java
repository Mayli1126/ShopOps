package com.shopops.catalog.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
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
import com.shopops.catalog.dto.ProductCreateRequest;
import com.shopops.catalog.dto.ProductDraftSkuRequest;
import com.shopops.catalog.repository.CatalogCategoryRepository;
import com.shopops.catalog.repository.CatalogRows.OpsProductRow;
import com.shopops.catalog.repository.OpsProductRepository;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.security.StoreContext;
import com.shopops.common.security.StoreContextHolder;
import com.shopops.common.support.OpsSupport;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** CONFIRMATION CREATE_PRODUCT_DRAFT: execution reuses OpsProductWriteService create DRAFT. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class CreateProductDraftActionHandler implements ActionHandler {
    private final OpsProductWriteService writeService;
    private final OpsProductService readService;
    private final OpsProductRepository repository;
    private final CatalogCategoryRepository categoryRepository;
    private final StoreAuthzService authzService;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public CreateProductDraftActionHandler(OpsProductWriteService writeService,
                                           OpsProductService readService,
                                           OpsProductRepository repository,
                                           CatalogCategoryRepository categoryRepository,
                                           StoreAuthzService authzService,
                                           JdbcTemplate jdbcTemplate,
                                           ObjectMapper objectMapper) {
        this.writeService = writeService;
        this.readService = readService;
        this.repository = repository;
        this.categoryRepository = categoryRepository;
        this.authzService = authzService;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public String actionType() {
        return "CREATE_PRODUCT_DRAFT";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        ObjectNode effective = normalize(ctx.rawParams());
        validatePreconditions(ctx.storeId(), effective);
        String spuCode = effective.get("spu_code").asText();
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "创建商品草稿 " + spuCode;
        return new PreHookResult(effective, UuidV7.nextString(), 0L, summary, ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        ObjectNode params = normalize(ctx.params());
        OpsProductRow existing = findBySpu(ctx.storeId(), params.get("spu_code").asText());
        if (existing != null && ("ONLINE".equals(existing.status())
                || "PUBLISHING".equals(existing.status()))) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "spu_code 已存在");
        }
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        ObjectNode params = normalize(ctx.params());
        StoreContext previous = StoreContextHolder.get();
        try {
            StoreContextHolder.set(writeContext(ctx.requesterUserId(), ctx.storeId()));
            String spuCode = params.get("spu_code").asText();
            OpsProductRow existing = findBySpu(ctx.storeId(), spuCode);
            if (existing != null) {
                // Idempotent recovery for the same approval execution retry.
                OpsProductDetailResponse detail = readService.getProduct(existing.id());
                return new ActionExecutionResult(result(detail));
            }
            ProductCreateRequest request = new ProductCreateRequest(
                    spuCode, params.get("category_id").asText(), params.get("title").asText(),
                    params.path("brand").asText(""), params.path("description").asText(""),
                    stringList(params.get("selling_points")), stringList(params.get("images")),
                    skuRequests(params.get("skus")));
            OpsProductDetailResponse created = writeService.create(request);
            return new ActionExecutionResult(result(created));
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

    private void validatePreconditions(String storeId, ObjectNode params) {
        String categoryId = params.get("category_id").asText();
        if (categoryRepository.resolveSubtreeIds(categoryId).isEmpty()) {
            throw new ApiException(ErrorCode.NOT_FOUND, "类目不存在");
        }
        if (findBySpu(storeId, params.get("spu_code").asText()) != null) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "spu_code 已存在");
        }
        for (JsonNode sku : params.get("skus")) {
            String skuCode = sku.get("sku_code").asText();
            if (repository.findSkuByStoreCode(storeId, skuCode).isPresent()) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "sku_code 已存在");
            }
        }
    }

    private OpsProductRow findBySpu(String storeId, String spuCode) {
        java.util.List<String> ids = jdbcTemplate.query(
                "SELECT id FROM products WHERE store_id = ? AND spu_code = ? LIMIT 1",
                (rs, rowNum) -> rs.getString("id"), storeId, spuCode);
        if (ids.isEmpty()) {
            return null;
        }
        return repository.findProductById(ids.get(0)).orElse(null);
    }

    private StoreContext writeContext(String userId, String storeId) {
        StoreMembership membership = authzService.findActiveMembership(userId, storeId)
                .orElseThrow(() -> new ActionExecutionException("FORBIDDEN", false,
                        "申请人不是店铺 ACTIVE 成员"));
        return new StoreContext(userId, storeId, membership.role(), "NONE");
    }

    private ObjectNode normalize(JsonNode raw) {
        if (raw == null || !raw.isObject()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "params 必须为对象");
        }
        String spuCode = requireText(raw, "spu_code", 64);
        String categoryId = requireText(raw, "category_id", 36);
        if (!OpsSupport.isUuid(categoryId)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "category_id 必须为 UUID",
                    Map.of("field", "params.category_id"));
        }
        String title = requireText(raw, "title", 200);
        String brand = optionalText(raw, "brand", 128);
        String description = optionalText(raw, "description", 10000);
        JsonNode skus = raw.get("skus");
        if (skus == null || !skus.isArray() || skus.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "skus 不能为空",
                    Map.of("field", "params.skus"));
        }
        ObjectNode effective = objectMapper.createObjectNode();
        effective.put("spu_code", spuCode);
        effective.put("category_id", categoryId);
        effective.put("title", title);
        effective.put("brand", brand == null ? "" : brand);
        effective.put("description", description == null ? "" : description);
        if (raw.has("selling_points")) {
            requireStringArray(raw.get("selling_points"), "selling_points");
            effective.set("selling_points", raw.get("selling_points").deepCopy());
        }
        if (raw.has("images")) {
            requireStringArray(raw.get("images"), "images");
            effective.set("images", raw.get("images").deepCopy());
        }
        ArrayNode normalizedSkus = effective.putArray("skus");
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (JsonNode sku : skus) {
            if (sku == null || !sku.isObject()) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "skus 元素必须为对象",
                        Map.of("field", "params.skus"));
            }
            String skuCode = requireText(sku, "sku_code", 64);
            if (!seen.add(skuCode)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "sku_code 重复",
                        Map.of("field", "params.skus"));
            }
            long price = requireNonNegativeLong(sku, "price_cents", "params.skus.price_cents");
            long cost = requireNonNegativeLong(sku, "cost_cents", "params.skus.cost_cents");
            JsonNode spec = sku.get("spec");
            if (spec != null && !spec.isNull() && !spec.isObject()) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "spec 必须为对象",
                        Map.of("field", "params.skus.spec"));
            }
            ObjectNode item = normalizedSkus.addObject();
            item.put("sku_code", skuCode);
            item.set("spec", spec == null || spec.isNull()
                    ? objectMapper.createObjectNode() : spec.deepCopy());
            item.put("price_cents", price);
            item.put("cost_cents", cost);
        }
        return effective;
    }

    private List<ProductDraftSkuRequest> skuRequests(JsonNode skus) {
        List<ProductDraftSkuRequest> result = new ArrayList<>();
        for (JsonNode sku : skus) {
            JsonNode spec = sku.get("spec");
            result.add(new ProductDraftSkuRequest(null, sku.get("sku_code").asText(),
                    spec == null ? null : spec.deepCopy(), sku.get("price_cents").asLong(),
                    sku.get("cost_cents").asLong(), true));
        }
        return result;
    }

    private List<String> stringList(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        List<String> result = new ArrayList<>();
        for (JsonNode item : node) {
            result.add(item.asText());
        }
        return result;
    }

    private ObjectNode result(OpsProductDetailResponse detail) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("product_id", detail.id());
        result.put("spu_code", detail.spuCode());
        result.put("status", detail.status());
        result.put("version_no", detail.currentVersionNo());
        result.put("sku_count", detail.skus() == null ? 0 : detail.skus().size());
        return result;
    }

    private static String requireText(JsonNode node, String field, int max) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().trim().isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 不能为空",
                    Map.of("field", "params." + field));
        }
        String text = value.asText().trim();
        if (text.length() > max) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 长度超出限制",
                    Map.of("field", "params." + field));
        }
        return text;
    }

    private static String optionalText(JsonNode node, String field, int max) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 必须为字符串",
                    Map.of("field", "params." + field));
        }
        String text = value.asText().trim();
        if (text.length() > max) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 长度超出限制",
                    Map.of("field", "params." + field));
        }
        return text;
    }

    private static long requireNonNegativeLong(JsonNode node, String field, String path) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber() || value.asLong() < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 必须为非负整数",
                    Map.of("field", path));
        }
        return value.asLong();
    }

    private static void requireStringArray(JsonNode value, String field) {
        if (!value.isArray()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 必须为数组",
                    Map.of("field", "params." + field));
        }
        for (JsonNode item : value) {
            if (!item.isTextual()) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 元素必须为字符串",
                        Map.of("field", "params." + field));
            }
        }
    }
}
