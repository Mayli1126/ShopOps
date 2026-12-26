package com.shopops.catalog.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.catalog.dto.ComplianceResultResponse;
import com.shopops.catalog.repository.OpsProductRepository;
import com.shopops.catalog.service.ProductComplianceConfigService.ProductComplianceConfig;
import com.shopops.catalog.service.ProductSnapshotSupport.SkuSubject;
import com.shopops.catalog.service.ProductSnapshotSupport.Subject;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Deterministic D25 product compliance checker + persistence. */
@Service
public class ProductComplianceService {
    public static final String CHECKER_VERSION = "product-compliance-v1";

    private final ProductComplianceConfigService configService;
    private final OpsProductRepository repository;
    private final ObjectMapper objectMapper;
    private final SecurityAuditService securityAuditService;
    private final TransactionTemplate independentTx;

    public ProductComplianceService(ProductComplianceConfigService configService,
                                    OpsProductRepository repository,
                                    ObjectMapper objectMapper,
                                    SecurityAuditService securityAuditService,
                                    PlatformTransactionManager transactionManager) {
        this.configService = configService;
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.securityAuditService = securityAuditService;
        this.independentTx = new TransactionTemplate(transactionManager);
        this.independentTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Evaluation evaluate(String storeId, Subject subject, LocalDateTime now) {
        ProductComplianceConfig config = configService.load(storeId);
        ArrayNode issues = objectMapper.createArrayNode();
        if (blank(subject.title())) {
            addIssue(issues, "REQUIRED_FIELD", "ERROR", "title", "标题不能为空", "填写商品标题");
        }
        if (blank(subject.categoryId())) {
            addIssue(issues, "REQUIRED_FIELD", "ERROR", "category_id", "类目不能为空", "选择商品类目");
        }
        if (blank(subject.brand())) {
            addIssue(issues, "REQUIRED_FIELD", "ERROR", "brand", "品牌不能为空", "填写商品品牌");
        }
        if (blank(subject.description())) {
            addIssue(issues, "REQUIRED_FIELD", "ERROR", "description", "描述不能为空", "填写商品描述");
        }
        String title = subject.title() == null ? "" : subject.title().trim();
        if (!title.isEmpty() && title.length() > config.titleMaxChars()) {
            addIssue(issues, "TITLE_TOO_LONG", "ERROR", "title",
                    "标题长度超过限制 " + config.titleMaxChars(),
                    "精简标题到 " + config.titleMaxChars() + " 字以内");
        }
        String sellingText = joinedText(subject.sellingPoints());
        String titleAndPoints = (title + " " + sellingText + " "
                + (subject.description() == null ? "" : subject.description()))
                .toLowerCase(Locale.ROOT);
        for (String word : config.bannedWords()) {
            if (word != null && !word.isBlank()
                    && titleAndPoints.contains(word.toLowerCase(Locale.ROOT))) {
                addIssue(issues, "BANNED_WORD", "ERROR", "title",
                        "内容命中违禁词：" + word, "移除违禁词后重试");
            }
        }
        String brand = subject.brand() == null ? "" : subject.brand().trim();
        String brandCheck = (title + " " + brand + " " + sellingText).toLowerCase(Locale.ROOT);
        for (String protectedBrand : config.protectedBrands()) {
            if (protectedBrand == null || protectedBrand.isBlank()) {
                continue;
            }
            String term = protectedBrand.toLowerCase(Locale.ROOT);
            if (brandCheck.contains(term) && !brand.equalsIgnoreCase(protectedBrand.trim())) {
                addIssue(issues, "BRAND_INFRINGEMENT", "ERROR", "brand",
                        "疑似品牌侵权：" + protectedBrand, "核对品牌授权或修改品牌字段");
            }
        }
        List<SkuSubject> activeSkus = new ArrayList<>();
        for (SkuSubject sku : subject.skus()) {
            if ("ACTIVE".equals(sku.status())) {
                activeSkus.add(sku);
            }
        }
        if (activeSkus.isEmpty()) {
            addIssue(issues, "NO_ACTIVE_SKU", "ERROR", "skus", "至少需要一个可用 SKU",
                    "添加或启用 SKU");
        }
        for (SkuSubject sku : subject.skus()) {
            String field = "skus." + (sku.skuCode() == null ? "unknown" : sku.skuCode())
                    + ".price_cents";
            long price = sku.priceCents();
            long cost = sku.costCents();
            boolean priceError = false;
            if (price <= 0) {
                addIssue(issues, "PRICE_ANOMALY", "ERROR", field, "SKU 价格必须大于 0",
                        "设置合法售价");
                priceError = true;
            }
            if (cost < 0) {
                addIssue(issues, "PRICE_ANOMALY", "ERROR",
                        "skus." + sku.skuCode() + ".cost_cents", "SKU 成本不能为负",
                        "设置合法成本");
                priceError = true;
            }
            if (!priceError && cost > 0) {
                if (price > cost * config.maxPriceCostRatio()) {
                    addIssue(issues, "PRICE_ANOMALY", "ERROR", field, "SKU 价格明显高于成本",
                            "核对价格与成本");
                    priceError = true;
                } else if (price < cost * config.minPriceCostRatio()) {
                    addIssue(issues, "PRICE_ANOMALY", "ERROR", field, "SKU 价格明显低于成本",
                            "核对价格与成本");
                    priceError = true;
                } else if (price < cost) {
                    addIssue(issues, "PRICE_BELOW_COST", "WARNING", field, "SKU 价格低于成本",
                            "确认是否促销");
                }
            }
        }
        if (subject.images() == null || !subject.images().isArray() || subject.images().isEmpty()) {
            addIssue(issues, "MISSING_IMAGES", "WARNING", "images", "缺少商品图片", "补充图片");
        }
        if (subject.sellingPoints() == null || !subject.sellingPoints().isArray()
                || subject.sellingPoints().isEmpty()) {
            addIssue(issues, "MISSING_SELLING_POINTS", "WARNING", "selling_points",
                    "缺少卖点", "补充商品卖点");
        }
        boolean hasError = false;
        for (JsonNode issue : issues) {
            if ("ERROR".equals(issue.path("severity").asText())) {
                hasError = true;
                break;
            }
        }
        String status = hasError ? "FAIL" : "PASS";
        return new Evaluation(status, issues, CHECKER_VERSION, now);
    }

    public ComplianceResultResponse record(String storeId, String productId, int versionNo,
                                           Evaluation evaluation, String operatorId, String source,
                                           LocalDateTime now, boolean independent) {
        Runnable action = () -> {
            String issuesJson;
            try {
                issuesJson = objectMapper.writeValueAsString(evaluation.issues());
            } catch (Exception ex) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize compliance issues");
            }
            repository.insertComplianceCheck(UuidV7.nextString(), storeId, productId, versionNo,
                    evaluation.status(), issuesJson, evaluation.checkerVersion(), evaluation.checkedAt(),
                    now);
            repository.updateComplianceStatus(productId, evaluation.status(), now);
            java.util.Map<String, Object> after = new java.util.LinkedHashMap<>();
            after.put("product_id", productId);
            after.put("version_no", versionNo);
            after.put("status", evaluation.status());
            after.put("issue_count", evaluation.issues().size());
            after.put("checker_version", evaluation.checkerVersion());
            securityAuditService.recordStore(storeId, operatorId == null ? "SYSTEM" : "USER",
                    operatorId, source, "PRODUCT", productId, "PRODUCT_COMPLIANCE_CHECKED", null,
                    after);
        };
        if (independent) {
            independentTx.executeWithoutResult(tx -> action.run());
        } else {
            action.run();
        }
        return new ComplianceResultResponse(productId, versionNo, evaluation.status(),
                evaluation.issues(), evaluation.checkerVersion(), evaluation.checkedAt());
    }

    public void requirePass(String storeId, Subject subject, LocalDateTime now) {
        Evaluation evaluation = evaluate(storeId, subject, now);
        if (!"PASS".equals(evaluation.status())) {
            throw new ApiException(ErrorCode.PRODUCT_COMPLIANCE_FAILED, "商品合规检查未通过",
                    Map.of("issues", evaluation.issues()));
        }
    }

    public static Map<String, Object> issueSummary(Evaluation evaluation) {
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("status", evaluation.status());
        map.put("issues", evaluation.issues());
        map.put("checker_version", evaluation.checkerVersion());
        return map;
    }

    private void addIssue(ArrayNode issues, String code, String severity, String field,
                          String message, String suggestion) {
        ObjectNode issue = issues.addObject();
        issue.put("code", code);
        issue.put("severity", severity);
        issue.put("field", field);
        issue.put("message", message);
        issue.put("suggestion", suggestion);
    }

    private static String joinedText(JsonNode array) {
        if (array == null || !array.isArray()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (JsonNode item : array) {
            if (item.isTextual()) {
                builder.append(item.asText()).append(' ');
            }
        }
        return builder.toString();
    }

    private static boolean blank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public record Evaluation(String status, ArrayNode issues, String checkerVersion,
                             LocalDateTime checkedAt) {
    }
}
