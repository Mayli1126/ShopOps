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
import com.shopops.catalog.repository.CatalogRows.ProductVersionRow;
import com.shopops.catalog.service.ProductComplianceService.Evaluation;
import com.shopops.catalog.service.ProductSnapshotSupport.SkuSubject;
import com.shopops.catalog.service.ProductSnapshotSupport.Subject;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Production ROLLBACK_PRODUCT_VERSION handler (D25): append new ROLLBACK version, never overwrite history. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class RollbackProductVersionActionHandler implements ActionHandler {
    private static final Set<String> ALLOWED = Set.of("ONLINE", "OFFLINE");

    private final CatalogActionSupport support;

    public RollbackProductVersionActionHandler(CatalogActionSupport support) {
        this.support = support;
    }

    @Override
    public String actionType() {
        return "ROLLBACK_PRODUCT_VERSION";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        RawRollbackParams params = parseRawParams(ctx.rawParams());
        OpsProductRow product = support.lockProduct(params.productId(), ctx.storeId(),
                ctx.requesterUserId());
        if (!ALLOWED.contains(product.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "当前商品状态不可回滚",
                    Map.of("status", product.status()));
        }
        ProductVersionRow target = requireTarget(product, params.targetVersionNo());
        Subject targetSubject = support.snapshots().fromSnapshot(product.id(), product.storeId(),
                support.snapshots().readObject(target.snapshotJson()));
        Evaluation evaluation = support.compliance().evaluate(ctx.storeId(), targetSubject, ctx.now());
        if (!"PASS".equals(evaluation.status())) {
            throw new ApiException(ErrorCode.PRODUCT_COMPLIANCE_FAILED, "目标版本合规检查未通过",
                    Map.of("issues", evaluation.issues(), "target_version_no", params.targetVersionNo()));
        }
        ObjectNode effective = support.mapper().createObjectNode();
        effective.put("product_id", product.id());
        effective.put("target_version_no", params.targetVersionNo());
        effective.put("expected_version", product.version());
        effective.put("version_no", product.currentVersionNo());
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "回滚商品到版本 " + params.targetVersionNo();
        return new PreHookResult(effective, product.id(), product.version(), summary,
                ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        Params params = parseParams(ctx.params());
        OpsProductRow product = support.lockProduct(params.productId(), ctx.storeId(),
                ctx.actorUserId());
        verifyDecision(product, params, ctx.expectedBizVersion());
        ProductVersionRow target = requireTarget(product, params.targetVersionNo());
        Evaluation evaluation = support.compliance().evaluate(ctx.storeId(),
                support.snapshots().fromSnapshot(product.id(), product.storeId(),
                        support.snapshots().readObject(target.snapshotJson())), ctx.now());
        if (!"PASS".equals(evaluation.status())) {
            throw new ActionExecutionException("PRODUCT_COMPLIANCE_FAILED", false, "目标版本合规检查未通过");
        }
    }

    private void verifyDecision(OpsProductRow product, Params params, Long expectedVersion) {
        if (!ALLOWED.contains(product.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "当前商品状态不可回滚");
        }
        if (expectedVersion == null || product.version() != expectedVersion
                || product.currentVersionNo() != params.currentVersionNo()) {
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
        verifyDecision(product, params, params.expectedVersion());
        ProductVersionRow target = requireTarget(product, params.targetVersionNo());
        Subject targetSubject = support.snapshots().fromSnapshot(product.id(), product.storeId(),
                support.snapshots().readObject(target.snapshotJson()));
        if (targetSubject.title() == null) {
            targetSubject = new Subject(product.id(), product.storeId(), product.spuCode(),
                    product.categoryId(), product.title(), product.brand(), product.description(),
                    (JsonNode) null, (JsonNode) null, targetSubject.skus());
        }
        Evaluation evaluation = support.compliance().evaluate(ctx.storeId(),
                completeSubject(product, targetSubject), now);
        if (!"PASS".equals(evaluation.status())) {
            throw new ActionExecutionException("PRODUCT_COMPLIANCE_FAILED", false, "目标版本合规检查未通过");
        }
        Subject applied = completeSubject(product, targetSubject);
        applySkus(product, applied.skus(), now);
        int newVersionNo = product.currentVersionNo() + 1;
        int updated = support.repository().updateProduct(product.id(), product.version(),
                applied.title(), applied.brand(), applied.description(),
                support.snapshots().toJson(applied.sellingPoints()),
                support.snapshots().toJson(applied.images()), product.status(), newVersionNo,
                evaluation.status(), ctx.actorUserId(), now);
        if (updated != 1) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "商品状态并发冲突");
        }
        List<OpsSkuRow> finalSkus = support.repository().listOpsSkus(ctx.storeId(), product.id());
        Subject snapshotSubject = new Subject(product.id(), product.storeId(), product.spuCode(),
                product.categoryId(), applied.title(), applied.brand(), applied.description(),
                applied.sellingPoints(), applied.images(),
                finalSkus.stream().map(sku -> new SkuSubject(sku.id(), sku.skuCode(),
                        support.snapshots().readObject(sku.specJson()), sku.priceCents(),
                        sku.costCents(), sku.status())).toList());
        support.compliance().record(product.storeId(), product.id(), newVersionNo, evaluation,
                ctx.actorUserId(), CatalogActionSupport.SOURCE, now, false);
        support.appendVersion(product, newVersionNo, support.snapshotJson(snapshotSubject),
                support.complianceJson(evaluation), ctx.actorUserId(), "ROLLBACK", now);
        support.auditProduct(product.storeId(), product.id(), ctx.actorUserId(),
                "PRODUCT_ROLLED_BACK", product.status(), product.status(), newVersionNo,
                "target_version_no=" + params.targetVersionNo(), now);
        ObjectNode result = support.mapper().createObjectNode();
        result.put("product_id", product.id());
        result.put("status", product.status());
        result.put("version_no", newVersionNo);
        result.put("target_version_no", params.targetVersionNo());
        return new ActionExecutionResult(result);
    }

    private void applySkus(OpsProductRow product, List<SkuSubject> targetSkus, LocalDateTime now) {
        for (SkuSubject target : targetSkus) {
            OpsSkuRow existing = null;
            if (CatalogActionSupport.isUuid(target.id())) {
                OpsSkuRow byId = support.repository().findSkuByIdForUpdate(target.id()).orElse(null);
                if (byId != null && !product.id().equals(byId.productId())) {
                    throw new ApiException(ErrorCode.PRODUCT_VERSION_CONFLICT, "目标版本 SKU 冲突");
                }
                if (byId != null && !product.storeId().equals(byId.storeId())) {
                    throw new ApiException(ErrorCode.PRODUCT_VERSION_CONFLICT, "目标版本 SKU 冲突");
                }
                existing = byId;
            }
            if (existing == null && target.skuCode() != null) {
                OpsSkuRow byCode = support.repository().findSkuByStoreCode(product.storeId(),
                        target.skuCode()).orElse(null);
                if (byCode != null && !product.id().equals(byCode.productId())) {
                    throw new ApiException(ErrorCode.PRODUCT_VERSION_CONFLICT, "目标版本 SKU 编码冲突");
                }
                existing = byCode;
            }
            String status = target.status() == null ? "ACTIVE" : target.status();
            String specJson = target.spec() == null ? null : support.snapshots().toJson(target.spec());
            if (existing == null) {
                String skuId = CatalogActionSupport.isUuid(target.id()) ? target.id() : UuidV7.nextString();
                String skuCode = target.skuCode() == null ? skuId.substring(0, 8) : target.skuCode();
                support.repository().insertSku(skuId, product.storeId(), product.id(), skuCode,
                        specJson, target.priceCents(), target.costCents(), status, now);
                support.repository().insertInventoryIfAbsent(product.storeId(), skuId, now);
            } else {
                support.repository().updateSku(existing.id(), existing.version(),
                        target.skuCode() == null ? existing.skuCode() : target.skuCode(),
                        specJson, target.priceCents(), target.costCents(), status, now);
            }
        }
    }

    private Subject completeSubject(OpsProductRow product, Subject target) {
        String title = target.title() != null ? target.title() : product.title();
        String brand = target.brand() != null ? target.brand() : product.brand();
        String description = target.description() != null ? target.description()
                : product.description();
        JsonNode selling = target.sellingPoints() != null ? target.sellingPoints()
                : support.snapshots().readArray(product.sellingPointsJson());
        JsonNode images = target.images() != null ? target.images()
                : support.snapshots().readArray(product.imagesJson());
        return new Subject(product.id(), product.storeId(), product.spuCode(),
                target.categoryId() != null ? target.categoryId() : product.categoryId(),
                title, brand, description, selling, images, target.skus());
    }

    private ProductVersionRow requireTarget(OpsProductRow product, int targetVersionNo) {
        return support.repository().findVersion(product.id(), targetVersionNo).orElseThrow(() ->
                new ApiException(ErrorCode.PRODUCT_VERSION_CONFLICT, "目标版本不存在",
                        Map.of("target_version_no", targetVersionNo)));
    }

    private static RawRollbackParams parseRawParams(JsonNode params) {
        String productId = CatalogActionSupport.text(params, "product_id");
        if (productId == null || !CatalogActionSupport.isUuid(productId)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "product_id 必须为 UUID",
                    Map.of("field", "product_id"));
        }
        JsonNode target = params.get("target_version_no");
        if (target == null || !target.isIntegralNumber() || target.asInt() < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "target_version_no 非法");
        }
        return new RawRollbackParams(productId, target.asInt());
    }

    private static Params parseParams(JsonNode params) {
        RawRollbackParams raw = parseRawParams(params);
        JsonNode expected = params.get("expected_version");
        JsonNode version = params.get("version_no");
        if (expected == null || !expected.isIntegralNumber() || expected.asLong() < 0
                || version == null || !version.isIntegralNumber() || version.asInt() < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "回滚参数非法");
        }
        return new Params(raw.productId(), raw.targetVersionNo(), expected.asLong(),
                version.asInt());
    }

    private record RawRollbackParams(String productId, int targetVersionNo) {
    }

    private record Params(String productId, int targetVersionNo, long expectedVersion,
                          int currentVersionNo) {
    }
}
