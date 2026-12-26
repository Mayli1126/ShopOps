package com.shopops.catalog.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionExecutionFailedContext;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.catalog.repository.CatalogRows.OpsProductRow;
import com.shopops.catalog.repository.CatalogRows.OpsSkuRow;
import com.shopops.catalog.service.ProductComplianceService.Evaluation;
import com.shopops.catalog.service.ProductSnapshotSupport.Subject;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Production PUBLISH_PRODUCT handler (D25): compliance gate, pending/decision writeback, 2-phase publish. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class PublishProductActionHandler implements ActionHandler {
    private static final Set<String> PROPOSE_ALLOWED = Set.of("DRAFT", "OFFLINE", "PUBLISH_FAILED");
    private static final Set<String> DECISION_RESET_ALLOWED = Set.of("PENDING_REVIEW", "APPROVED");

    private final CatalogActionSupport support;

    public PublishProductActionHandler(CatalogActionSupport support) {
        this.support = support;
    }

    @Override
    public String actionType() {
        return "PUBLISH_PRODUCT";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        String productId = requiredProductId(ctx.rawParams());
        LocalDateTime now = ctx.now();
        // Evaluate compliance before locking so a FAIL check persists independently of proposal rollback.
        OpsProductRow pre = support.repository().findProductById(productId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "商品不存在"));
        support.assertSameStore(pre, ctx.storeId(), ctx.requesterUserId(),
                "/api/ops/actions");
        if (!PROPOSE_ALLOWED.contains(pre.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "当前商品状态不可发起发布",
                    Map.of("status", pre.status()));
        }
        List<OpsSkuRow> preSkus = support.repository().listOpsSkus(ctx.storeId(), productId);
        Evaluation preEval = support.compliance().evaluate(ctx.storeId(),
                support.subject(pre, preSkus), now);
        if (!"PASS".equals(preEval.status())) {
            support.compliance().record(ctx.storeId(), productId, pre.currentVersionNo(), preEval,
                    ctx.requesterUserId(), CatalogActionSupport.CHECKER_SOURCE, now, true);
            throw new ApiException(ErrorCode.PRODUCT_COMPLIANCE_FAILED, "商品合规检查未通过",
                    Map.of("issues", preEval.issues(), "version_no", pre.currentVersionNo()));
        }
        OpsProductRow product = support.lockProduct(productId, ctx.storeId(), ctx.requesterUserId());
        if (!PROPOSE_ALLOWED.contains(product.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "当前商品状态不可发起发布",
                    Map.of("status", product.status()));
        }
        if (product.currentVersionNo() != pre.currentVersionNo()
                || product.version() != pre.version()) {
            throw new ApiException(ErrorCode.VERSION_CONFLICT, "商品版本已变化");
        }
        List<OpsSkuRow> skus = support.repository().listOpsSkus(ctx.storeId(), productId);
        Evaluation evaluation = support.compliance().evaluate(ctx.storeId(),
                support.subject(product, skus), now);
        if (!"PASS".equals(evaluation.status())) {
            support.compliance().record(ctx.storeId(), productId, product.currentVersionNo(),
                    evaluation, ctx.requesterUserId(), CatalogActionSupport.CHECKER_SOURCE, now, true);
            throw new ApiException(ErrorCode.PRODUCT_COMPLIANCE_FAILED, "商品合规检查未通过",
                    Map.of("issues", evaluation.issues(), "version_no", product.currentVersionNo()));
        }
        support.compliance().record(ctx.storeId(), productId, product.currentVersionNo(), evaluation,
                ctx.requesterUserId(), CatalogActionSupport.CHECKER_SOURCE, now, false);
        long newVersion = product.version() + 1;
        int updated = support.repository().updateProduct(productId, product.version(),
                product.title(), product.brand(), product.description(), product.sellingPointsJson(),
                product.imagesJson(), "PENDING_REVIEW", null, evaluation.status(),
                ctx.requesterUserId(), now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.VERSION_CONFLICT, "商品版本并发冲突");
        }
        support.auditProduct(product.storeId(), product.id(), ctx.requesterUserId(),
                "PRODUCT_PENDING_REVIEW", product.status(), "PENDING_REVIEW",
                product.currentVersionNo(), "compliance=PASS", now);
        ObjectNode effective = support.mapper().createObjectNode();
        effective.put("product_id", productId);
        effective.put("version_no", product.currentVersionNo());
        effective.put("expected_version", newVersion);
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "发布商品 " + product.spuCode();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("compliance_status", evaluation.status());
        evidence.put("version_no", product.currentVersionNo());
        evidence.put("checker_version", evaluation.checkerVersion());
        return new PreHookResult(effective, productId, newVersion, summary,
                ctx.evidence() != null ? ctx.evidence() : support.mapper().valueToTree(evidence));
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        ProductParams params = parseParams(ctx.params());
        OpsProductRow product = support.lockProduct(params.productId(), ctx.storeId(),
                ctx.actorUserId());
        if (!"PENDING_REVIEW".equals(product.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "商品当前状态不可审批");
        }
        if (ctx.expectedBizVersion() == null || product.version() != ctx.expectedBizVersion()
                || product.currentVersionNo() != params.versionNo()) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "商品版本已变化");
        }
        List<OpsSkuRow> skus = support.repository().listOpsSkus(ctx.storeId(), params.productId());
        Evaluation evaluation = support.compliance().evaluate(ctx.storeId(),
                support.subject(product, skus), ctx.now());
        if (!"PASS".equals(evaluation.status())) {
            throw new ActionExecutionException("PRODUCT_COMPLIANCE_FAILED", false, "商品合规检查未通过");
        }
    }

    @Override
    public void onDecision(ActionDecisionContext ctx) {
        ProductParams params = parseParams(ctx.params());
        OpsProductRow product = support.repository().findProductByIdForUpdate(params.productId())
                .orElseThrow(() -> new ApiException(ErrorCode.STATE_CONFLICT, "商品不存在"));
        if (!ctx.storeId().equals(product.storeId())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "商品与审批店铺不匹配");
        }
        String decision = ctx.decisionStatus() == null ? "" : ctx.decisionStatus();
        if ("APPROVED".equals(decision)) {
            if (!"PENDING_REVIEW".equals(product.status())) {
                return;
            }
            transition(product, "APPROVED", ctx.actorUserId(), "PRODUCT_APPROVED", ctx.now());
        } else if ("REJECTED".equals(decision)) {
            if (!"PENDING_REVIEW".equals(product.status())) {
                return;
            }
            transition(product, "REJECTED", ctx.actorUserId(), "PRODUCT_REJECTED", ctx.now());
        } else if ("REVISION_REQUESTED".equals(decision) || "CANCELLED".equals(decision)
                || "EXPIRED".equals(decision)) {
            if (!DECISION_RESET_ALLOWED.contains(product.status())) {
                return;
            }
            transition(product, "DRAFT", ctx.actorUserId(), "PRODUCT_DRAFT", ctx.now());
        }
    }

    private void transition(OpsProductRow product, String target, String actorId, String action,
                            LocalDateTime now) {
        int updated = support.repository().updateProduct(product.id(), product.version(),
                product.title(), product.brand(), product.description(), product.sellingPointsJson(),
                product.imagesJson(), target, null, product.complianceStatus(), actorId, now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.VERSION_CONFLICT, "商品版本并发冲突");
        }
        support.auditProduct(product.storeId(), product.id(), actorId, action, product.status(),
                target, product.currentVersionNo(), null, now);
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        ProductParams params = parseParams(ctx.params());
        LocalDateTime now = ctx.now();
        OpsProductRow product = support.repository().findProductByIdForUpdate(params.productId())
                .orElseThrow(() -> new ActionExecutionException("STATE_CONFLICT", false, "商品不存在"));
        if (!ctx.storeId().equals(product.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "商品与审批店铺不匹配");
        }
        if (!"APPROVED".equals(product.status()) && !"PUBLISH_FAILED".equals(product.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "商品当前状态不可发布");
        }
        if (product.currentVersionNo() != params.versionNo()) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "商品内容版本已变化");
        }
        List<OpsSkuRow> skus = support.repository().listOpsSkus(ctx.storeId(), params.productId());
        Subject subject = support.subject(product, skus);
        Evaluation evaluation = support.compliance().evaluate(ctx.storeId(), subject, now);
        if (!"PASS".equals(evaluation.status())) {
            throw new ActionExecutionException("PRODUCT_COMPLIANCE_FAILED", false, "商品合规检查未通过");
        }
        boolean hasActiveSku = skus.stream().anyMatch(sku -> "ACTIVE".equals(sku.status()));
        if (!hasActiveSku) {
            throw new ActionExecutionException("PRODUCT_COMPLIANCE_FAILED", false, "至少需要一个可用 SKU");
        }
        // APPROVED/PUBLISH_FAILED -> PUBLISHING -> ONLINE (same phase-1 transaction).
        int toPublishing = support.repository().updateProduct(product.id(), product.version(),
                product.title(), product.brand(), product.description(), product.sellingPointsJson(),
                product.imagesJson(), "PUBLISHING", null, evaluation.status(), ctx.actorUserId(), now);
        if (toPublishing != 1) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "商品发布状态并发冲突");
        }
        long afterPublishingVersion = product.version() + 1;
        int newVersionNo = params.versionNo() + 1;
        int toOnline = support.repository().updateProduct(product.id(), afterPublishingVersion,
                product.title(), product.brand(), product.description(), product.sellingPointsJson(),
                product.imagesJson(), "ONLINE", newVersionNo, evaluation.status(), ctx.actorUserId(),
                now);
        if (toOnline != 1) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "商品发布状态并发冲突");
        }
        support.compliance().record(product.storeId(), product.id(), newVersionNo, evaluation,
                ctx.actorUserId(), CatalogActionSupport.SOURCE, now, false);
        support.appendVersion(product, newVersionNo, support.snapshotJson(subject),
                support.complianceJson(evaluation), ctx.actorUserId(), "SUBMIT", now);
        support.auditProduct(product.storeId(), product.id(), ctx.actorUserId(), "PRODUCT_PUBLISHED",
                product.status(), "ONLINE", newVersionNo, "approved_version_no=" + params.versionNo(),
                now);
        ObjectNode result = support.mapper().createObjectNode();
        result.put("product_id", product.id());
        result.put("status", "ONLINE");
        result.put("version_no", newVersionNo);
        result.put("approved_version_no", params.versionNo());
        return new ActionExecutionResult(result);
    }

    @Override
    public void onExecutionFailed(ActionExecutionFailedContext ctx) {
        String productId = textOrNull(ctx.params(), "product_id");
        if (!CatalogActionSupport.isUuid(productId)) {
            return;
        }
        OpsProductRow product = support.repository().findProductByIdForUpdate(productId).orElse(null);
        if (product == null || !ctx.storeId().equals(product.storeId())) {
            return;
        }
        if ("ONLINE".equals(product.status()) || "DELETED".equals(product.status())) {
            return;
        }
        int updated = support.repository().updateProduct(product.id(), product.version(),
                product.title(), product.brand(), product.description(), product.sellingPointsJson(),
                product.imagesJson(), "PUBLISH_FAILED", null, product.complianceStatus(), null,
                ctx.now());
        if (updated == 1) {
            String error = ctx.errorMessage() == null ? ctx.errorType()
                    : com.shopops.aftersales.service.RefundSupport.truncate(ctx.errorMessage(), 256);
            support.auditProduct(product.storeId(), product.id(), null, "PRODUCT_PUBLISH_FAILED",
                    product.status(), "PUBLISH_FAILED", product.currentVersionNo(),
                    ctx.errorType() + ": " + error, ctx.now());
        }
    }

    private static String requiredProductId(JsonNode params) {
        String value = CatalogActionSupport.text(params, "product_id");
        if (value == null || !CatalogActionSupport.isUuid(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "product_id 必须为 UUID",
                    Map.of("field", "product_id"));
        }
        return value;
    }

    private static String textOrNull(JsonNode node, String field) {
        return node != null && node.has(field) && node.get(field).isTextual()
                ? node.get(field).asText() : null;
    }

    private static ProductParams parseParams(JsonNode params) {
        String productId = requiredProductId(params);
        JsonNode version = params.get("version_no");
        JsonNode expected = params.get("expected_version");
        if (version == null || !version.isIntegralNumber() || version.asInt() < 1
                || expected == null || !expected.isIntegralNumber() || expected.asLong() < 0) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "发布参数非法");
        }
        return new ProductParams(productId, version.asInt(), expected.asLong());
    }

    private record ProductParams(String productId, int versionNo, long expectedVersion) {
    }
}
