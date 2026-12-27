package com.shopops.catalog.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.repository.ApprovalRepository;
import com.shopops.approval.repository.ApprovalRows.ApprovalRow;
import com.shopops.approval.service.ApprovalEventService;
import com.shopops.authz.StoreAuthzService;
import com.shopops.authz.StoreRole;
import com.shopops.catalog.dto.ComplianceResultResponse;
import com.shopops.catalog.dto.OpsProductDetailResponse;
import com.shopops.catalog.dto.ProductCreateRequest;
import com.shopops.catalog.dto.ProductDraftSkuRequest;
import com.shopops.catalog.dto.ProductUpdateRequest;
import com.shopops.catalog.repository.CatalogRows.OpsProductRow;
import com.shopops.catalog.repository.CatalogRows.OpsSkuRow;
import com.shopops.catalog.repository.OpsProductRepository;
import com.shopops.catalog.service.ProductComplianceService.Evaluation;
import com.shopops.catalog.service.ProductSnapshotSupport.SkuSubject;
import com.shopops.catalog.service.ProductSnapshotSupport.Subject;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.security.StoreContext;
import com.shopops.common.security.StoreContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** T13 product write APIs: create DRAFT, edit allowed states, and compliance check trigger. */
@Service
public class OpsProductWriteService {
    private static final Set<String> UPDATE_ALLOWED = Set.of(
            "DRAFT", "PENDING_REVIEW", "APPROVED", "REJECTED", "OFFLINE", "PUBLISH_FAILED");
    private static final Set<String> COMPLIANCE_ALLOWED = Set.of(
            "DRAFT", "PENDING_REVIEW", "APPROVED", "REJECTED", "OFFLINE", "PUBLISH_FAILED");

    private final OpsProductRepository repository;
    private final OpsProductService readService;
    private final StoreAuthzService authzService;
    private final SecurityAuditService securityAuditService;
    private final ProductSnapshotSupport snapshotSupport;
    private final ProductComplianceService complianceService;
    private final ApprovalRepository approvalRepository;
    private final ApprovalEventService approvalEventService;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public OpsProductWriteService(OpsProductRepository repository,
                                  OpsProductService readService,
                                  StoreAuthzService authzService,
                                  SecurityAuditService securityAuditService,
                                  ProductSnapshotSupport snapshotSupport,
                                  ProductComplianceService complianceService,
                                  ApprovalRepository approvalRepository,
                                  ApprovalEventService approvalEventService,
                                  ObjectMapper objectMapper,
                                  JdbcTemplate jdbcTemplate,
                                  PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.readService = readService;
        this.authzService = authzService;
        this.securityAuditService = securityAuditService;
        this.snapshotSupport = snapshotSupport;
        this.complianceService = complianceService;
        this.approvalRepository = approvalRepository;
        this.approvalEventService = approvalEventService;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public OpsProductDetailResponse create(ProductCreateRequest request) {
        StoreContext context = requireWriteContext();
        ValidatedCreate input = validateCreate(request);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String productId = UuidV7.nextString();
        transactionTemplate.executeWithoutResult(tx -> {
            Integer existingSpu = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM products WHERE store_id = ? AND spu_code = ?",
                    Integer.class, context.storeId(), input.spuCode());
            if (existingSpu != null && existingSpu > 0) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "spu_code 已存在");
            }
            for (ValidatedSku sku : input.skus()) {
                if (repository.findSkuByStoreCode(context.storeId(), sku.skuCode()).isPresent()) {
                    throw new ApiException(ErrorCode.STATE_CONFLICT, "sku_code 已存在");
                }
            }
            repository.insertProduct(productId, context.storeId(), input.spuCode(), input.categoryId(),
                    input.title(), input.brand(), input.description(), input.sellingPointsJson(),
                    input.imagesJson(), context.userId(), now);
            List<SkuSubject> skuSubjects = new ArrayList<>();
            for (ValidatedSku sku : input.skus()) {
                String skuId = UuidV7.nextString();
                String status = sku.active() ? "ACTIVE" : "INACTIVE";
                repository.insertSku(skuId, context.storeId(), productId, sku.skuCode(),
                        sku.specJson(), sku.priceCents(), sku.costCents(), status, now);
                repository.insertInventoryIfAbsent(context.storeId(), skuId, now);
                skuSubjects.add(new SkuSubject(skuId, sku.skuCode(),
                        sku.specJson() == null ? null : snapshotSupport.readObject(sku.specJson()),
                        sku.priceCents(), sku.costCents(), status));
            }
            Subject subject = new Subject(productId, context.storeId(), input.spuCode(),
                    input.categoryId(), input.title(), input.brand(), input.description(),
                    snapshotSupport.readArray(input.sellingPointsJson()),
                    snapshotSupport.readArray(input.imagesJson()), List.copyOf(skuSubjects));
            ObjectNode snapshot = snapshotSupport.build(subject);
            repository.insertVersion(UuidV7.nextString(), context.storeId(), productId, 1,
                    snapshotSupport.toJson(snapshot), null, context.userId(), "CREATE", now);
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("product_id", productId);
            after.put("spu_code", input.spuCode());
            after.put("status", "DRAFT");
            after.put("version_no", 1);
            after.put("sku_count", input.skus().size());
            securityAuditService.recordStore(context.storeId(), "USER", context.userId(),
                    SecurityAuditService.SOURCE_OPS_API, "PRODUCT", productId, "PRODUCT_CREATED",
                    null, after);
        });
        return readService.getProduct(productId);
    }

    public OpsProductDetailResponse update(String productId, ProductUpdateRequest request) {
        return updateInternal(productId, request, false);
    }

    /** Execution path for the UPDATE_PRODUCT_DRAFT ActionHandler: never cancels its own approval. */
    public OpsProductDetailResponse updateFromApproval(String productId,
                                                       ProductUpdateRequest request) {
        return updateInternal(productId, request, true);
    }

    private OpsProductDetailResponse updateInternal(String productId, ProductUpdateRequest request,
                                                    boolean approvalExecution) {
        StoreContext context = requireWriteContext();
        if (!isUuid(productId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "商品不存在");
        }
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        boolean skipApproval = approvalExecution;
        transactionTemplate.executeWithoutResult(tx -> updateInTx(context, productId, request, now,
                skipApproval));
        return readService.getProduct(productId);
    }

    private void updateInTx(StoreContext context, String productId, ProductUpdateRequest request,
                            LocalDateTime now, boolean approvalExecution) {
        OpsProductRow pre = repository.findProductById(productId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "商品不存在"));
        ensureStore(context, pre);
        if (pre.deletedAt() != null || "DELETED".equals(pre.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "商品已删除");
        }
        if (!UPDATE_ALLOWED.contains(pre.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "当前商品状态不可编辑",
                    Map.of("status", pre.status()));
        }
        ApprovalRow activeApproval = approvalExecution ? null : approvalRepository
                .findCurrentByBiz(context.storeId(), "product", productId).orElse(null);
        if (activeApproval != null) {
            activeApproval = approvalRepository.findByIdForUpdate(activeApproval.id()).orElse(null);
        }
        OpsProductRow product = repository.findProductByIdForUpdate(productId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "商品不存在"));
        ensureStore(context, product);
        if (product.deletedAt() != null || "DELETED".equals(product.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "商品已删除");
        }
        if (!UPDATE_ALLOWED.contains(product.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "当前商品状态不可编辑",
                    Map.of("status", product.status()));
        }
        if (request.expectedVersion() != null && request.expectedVersion() != product.version()) {
            throw new ApiException(ErrorCode.PRODUCT_VERSION_CONFLICT, "商品版本不一致",
                    Map.of("expected_version", request.expectedVersion(),
                            "current_version", product.version()));
        }
        List<OpsSkuRow> existingSkus = repository.listOpsSkus(context.storeId(), productId);
        String oldTitle = product.title();
        String oldBrand = product.brand();
        String oldDescription = product.description();
        JsonNode oldSelling = snapshotSupport.readArray(product.sellingPointsJson());
        JsonNode oldImages = snapshotSupport.readArray(product.imagesJson());

        String newTitle = request.title() != null ? validateTitle(request.title()) : oldTitle;
        String newBrand = request.brand() != null ? normalizeNullable(request.brand()) : oldBrand;
        String newDescription = request.description() != null
                ? normalizeNullable(request.description()) : oldDescription;
        JsonNode newSelling = request.sellingPoints() != null
                ? objectMapper.valueToTree(request.sellingPoints()) : oldSelling;
        JsonNode newImages = request.images() != null
                ? objectMapper.valueToTree(request.images()) : oldImages;
        boolean contentChanged = !oldTitle.equals(newTitle)
                || !java.util.Objects.equals(oldBrand, newBrand)
                || !java.util.Objects.equals(oldDescription, newDescription)
                || !jsonEquals(oldSelling, newSelling)
                || !jsonEquals(oldImages, newImages);
        String newSellingJson = serialiseNullable(newSelling);
        String newImagesJson = serialiseNullable(newImages);

        boolean skuChanged = false;
        if (request.skus() != null) {
            skuChanged = upsertSkus(context, productId, existingSkus, request.skus(), now);
        }
        contentChanged = contentChanged || skuChanged;
        boolean stateReset = "PENDING_REVIEW".equals(product.status())
                || "APPROVED".equals(product.status());
        boolean toDraft = !"DRAFT".equals(product.status());
        if (!contentChanged && !stateReset && !toDraft) {
            return;
        }
        String newStatus = "DRAFT";
        Integer newVersionNo = contentChanged ? product.currentVersionNo() + 1 : null;
        String newCompliance = contentChanged ? null : product.complianceStatus();
        int updated = repository.updateProduct(productId, product.version(), newTitle, newBrand,
                newDescription, newSellingJson, newImagesJson, newStatus, newVersionNo,
                newCompliance, context.userId(), now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.PRODUCT_VERSION_CONFLICT, "商品版本并发冲突");
        }
        if (!approvalExecution && activeApproval != null
                && ("PENDING".equals(activeApproval.status())
                || "APPROVED".equals(activeApproval.status()))) {
            cancelApproval(activeApproval, context.userId(), now);
        }
        if (contentChanged) {
            List<OpsSkuRow> finalSkus = repository.listOpsSkus(context.storeId(), productId);
            Subject subject = new Subject(productId, context.storeId(), product.spuCode(),
                    product.categoryId(), newTitle, newBrand, newDescription, newSelling, newImages,
                    finalSkus.stream().map(sku -> new SkuSubject(sku.id(), sku.skuCode(),
                            snapshotSupport.readObject(sku.specJson()), sku.priceCents(),
                            sku.costCents(), sku.status())).toList());
            ObjectNode snapshot = snapshotSupport.build(subject);
            repository.insertVersion(UuidV7.nextString(), context.storeId(), productId,
                    newVersionNo, snapshotSupport.toJson(snapshot), null, context.userId(),
                    "DRAFT_EDIT", now);
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", product.status());
        before.put("version_no", product.currentVersionNo());
        before.put("version", product.version());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", newStatus);
        after.put("version_no", newVersionNo == null ? product.currentVersionNo() : newVersionNo);
        after.put("content_changed", contentChanged);
        after.put("approval_cancelled", activeApproval != null);
        securityAuditService.recordStore(context.storeId(), "USER", context.userId(),
                SecurityAuditService.SOURCE_OPS_API, "PRODUCT", productId, "PRODUCT_UPDATED",
                before, after);
    }

    private boolean upsertSkus(StoreContext context, String productId, List<OpsSkuRow> existingSkus,
                               List<ProductDraftSkuRequest> requested, LocalDateTime now) {
        Set<String> seenCodes = new HashSet<>();
        Map<String, OpsSkuRow> byId = new LinkedHashMap<>();
        Map<String, OpsSkuRow> byCode = new LinkedHashMap<>();
        for (OpsSkuRow sku : existingSkus) {
            byId.put(sku.id(), sku);
            byCode.put(sku.skuCode(), sku);
        }
        boolean changed = false;
        for (ProductDraftSkuRequest req : requested) {
            if (req == null) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "SKU 不能为空",
                        Map.of("field", "skus"));
            }
            ValidatedSku sku = validateSku(req);
            if (!seenCodes.add(sku.skuCode())) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "SKU 编码重复",
                        Map.of("field", "skus"));
            }
            OpsSkuRow target = null;
            if (req.skuId() != null && !req.skuId().isBlank()) {
                if (!isUuid(req.skuId())) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "sku_id 必须为 UUID",
                            Map.of("field", "skus"));
                }
                target = repository.findSkuByIdForUpdate(req.skuId()).orElse(null);
                if (target == null || target.deletedAt() != null
                        || !productId.equals(target.productId())
                        || !context.storeId().equals(target.storeId())) {
                    throw new ApiException(ErrorCode.NOT_FOUND, "SKU 不存在",
                            Map.of("field", "skus"));
                }
            } else {
                target = byCode.get(sku.skuCode());
                if (target == null) {
                    OpsSkuRow storeSku = repository.findSkuByStoreCode(context.storeId(),
                            sku.skuCode()).orElse(null);
                    if (storeSku != null && !productId.equals(storeSku.productId())) {
                        throw new ApiException(ErrorCode.STATE_CONFLICT, "sku_code 已存在");
                    }
                }
            }
            String status = sku.active() == null ? (target == null ? "ACTIVE" : target.status())
                    : (sku.active() ? "ACTIVE" : "INACTIVE");
            if (target == null) {
                String skuId = UuidV7.nextString();
                repository.insertSku(skuId, context.storeId(), productId, sku.skuCode(),
                        sku.specJson(), sku.priceCents(), sku.costCents(), status, now);
                repository.insertInventoryIfAbsent(context.storeId(), skuId, now);
                changed = true;
            } else {
                if (!productId.equals(target.productId())) {
                    throw new ApiException(ErrorCode.STATE_CONFLICT, "sku_code 已存在");
                }
                boolean same = target.skuCode().equals(sku.skuCode())
                        && jsonEquals(snapshotSupport.readObject(target.specJson()),
                        sku.specJson() == null ? null : snapshotSupport.readObject(sku.specJson()))
                        && target.priceCents() == sku.priceCents()
                        && target.costCents() == sku.costCents()
                        && target.status().equals(status);
                if (!same) {
                    if (!target.skuCode().equals(sku.skuCode())) {
                        OpsSkuRow conflict = repository.findSkuByStoreCode(context.storeId(),
                                sku.skuCode()).orElse(null);
                        if (conflict != null && !conflict.id().equals(target.id())) {
                            throw new ApiException(ErrorCode.STATE_CONFLICT, "sku_code 已存在");
                        }
                    }
                    int updated = repository.updateSku(target.id(), target.version(), sku.skuCode(),
                            sku.specJson(), sku.priceCents(), sku.costCents(), status, now);
                    if (updated != 1) {
                        throw new ApiException(ErrorCode.STATE_CONFLICT, "SKU 并发冲突");
                    }
                    changed = true;
                }
            }
        }
        return changed;
    }

    public ComplianceResultResponse checkCompliance(String productId) {
        StoreContext context = requireWriteContext();
        if (!isUuid(productId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "商品不存在");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        return transactionTemplate.execute(tx -> {
            OpsProductRow product = repository.findProductByIdForUpdate(productId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "商品不存在"));
            ensureStore(context, product);
            if (product.deletedAt() != null || "DELETED".equals(product.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "商品已删除");
            }
            if (!COMPLIANCE_ALLOWED.contains(product.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "当前商品状态不可执行合规检查",
                        Map.of("status", product.status()));
            }
            List<OpsSkuRow> skus = repository.listOpsSkus(context.storeId(), productId);
            Subject subject = snapshotSupport.fromProduct(product, skus);
            Evaluation evaluation = complianceService.evaluate(context.storeId(), subject, now);
            return complianceService.record(context.storeId(), productId, product.currentVersionNo(),
                    evaluation, context.userId(), SecurityAuditService.SOURCE_OPS_API, now, false);
        });
    }

    private ValidatedCreate validateCreate(ProductCreateRequest request) {
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        String spuCode = requireText(request.spuCode(), "spu_code", 64);
        String categoryId = requireUuid(request.categoryId(), "category_id");
        if (!categoryExists(categoryId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "类目不存在");
        }
        String title = validateTitle(request.title());
        String brand = validateLength(request.brand(), "brand", 128);
        String description = validateLength(request.description(), "description", 10000);
        String sellingJson = serialiseList(request.sellingPoints(), "selling_points");
        String imagesJson = serialiseList(request.images(), "images");
        if (request.skus() == null || request.skus().isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "skus 不能为空",
                    Map.of("field", "skus"));
        }
        List<ValidatedSku> skus = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        for (ProductDraftSkuRequest skuReq : request.skus()) {
            ValidatedSku sku = validateSku(skuReq);
            if (!codes.add(sku.skuCode())) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "SKU 编码重复",
                        Map.of("field", "skus"));
            }
            skus.add(sku);
        }
        return new ValidatedCreate(spuCode, categoryId, title, brand, description,
                sellingJson, imagesJson, List.copyOf(skus));
    }

    private ValidatedSku validateSku(ProductDraftSkuRequest req) {
        if (req == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "SKU 不能为空",
                    Map.of("field", "skus"));
        }
        String skuCode = requireText(req.skuCode(), "skus.sku_code", 64);
        if (req.priceCents() == null || req.priceCents() < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "price_cents 必须为非负整数",
                    Map.of("field", "skus.price_cents"));
        }
        if (req.costCents() == null || req.costCents() < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "cost_cents 必须为非负整数",
                    Map.of("field", "skus.cost_cents"));
        }
        JsonNode spec = req.spec();
        if (spec != null && !spec.isNull() && !spec.isObject()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "spec 必须为对象",
                    Map.of("field", "skus.spec"));
        }
        String specJson = spec == null || spec.isNull() ? null : snapshotSupport.toJson(spec);
        return new ValidatedSku(req.skuId(), skuCode, specJson, req.priceCents(),
                req.costCents(), req.active());
    }

    private void cancelApproval(ApprovalRow approval, String userId, LocalDateTime now) {
        int updated = approvalRepository.transitionDecision(approval.id(), approval.status(),
                "CANCELLED", userId, now, "PRODUCT_EDITED", approval.version(), now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "审批状态并发冲突");
        }
        approvalEventService.appendEvent(approval.storeId(), approval.id(), "CANCELLED", userId,
                "商品编辑终止审批", now);
        approvalEventService.appendAudit(approval.storeId(), approval.id(), approval.agentRunId(),
                "USER", userId, SecurityAuditService.SOURCE_OPS_API, "APPROVAL_CANCELLED",
                Map.of("status", approval.status()),
                approvalEventService.auditSnapshot(approval, "CANCELLED", "PRODUCT_EDITED"));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approval_id", approval.id());
        payload.put("approval_mode", approval.approvalMode());
        payload.put("action_type", approval.actionType());
        payload.put("status", "CANCELLED");
        approvalEventService.appendOutbox("approval.decided", approval.storeId(), approval.id(),
                approval.version() + 1, payload);
    }

    private StoreContext requireWriteContext() {
        StoreContext context = StoreContextHolder.get();
        if (context == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        if (!authzService.hasAnyRole(context.userId(), context.storeId(),
                List.of(StoreRole.STORE_ADMIN, StoreRole.OPS))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "当前角色无权操作商品");
        }
        return context;
    }

    private void ensureStore(StoreContext context, OpsProductRow product) {
        if (!context.storeId().equals(product.storeId())) {
            securityAuditService.recordAccessDenied(product.storeId(), context.userId(),
                    SecurityAuditService.SOURCE_OPS_API, "CROSS_STORE_ACCESS_DENIED",
                    "product_belongs_to_other_store", "/api/ops/products/" + product.id());
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS,
                    ErrorCode.CROSS_STORE_ACCESS.description());
        }
    }

    private boolean categoryExists(String categoryId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM categories WHERE id = ? AND status = 'ACTIVE'",
                Integer.class, categoryId);
        return count != null && count > 0;
    }

    private static String validateTitle(String raw) {
        return requireText(raw, "title", 255);
    }

    private static String requireText(String raw, String field, int maxLength) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 不能为空",
                    Map.of("field", field));
        }
        String value = raw.trim();
        if (value.length() > maxLength) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 长度超出限制",
                    Map.of("field", field));
        }
        return value;
    }

    private static String validateLength(String raw, String field, int maxLength) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.length() > maxLength) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 长度超出限制",
                    Map.of("field", field));
        }
        return value.isEmpty() ? null : value;
    }

    private static String normalizeNullable(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        return value.isEmpty() ? null : value;
    }

    private static String requireUuid(String raw, String field) {
        if (raw == null || !isUuid(raw.trim())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 必须为 UUID",
                    Map.of("field", field));
        }
        return raw.trim();
    }

    private String serialiseList(List<String> values, String field) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value == null) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 元素不能为空",
                        Map.of("field", field));
            }
        }
        try {
            return objectMapper.writeValueAsString(values);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 序列化失败",
                    Map.of("field", field));
        }
    }

    private String serialiseNullable(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        return snapshotSupport.toJson(node);
    }

    private static boolean jsonEquals(JsonNode left, JsonNode right) {
        if (left == null || left.isNull()) {
            return right == null || right.isNull();
        }
        if (right == null || right.isNull()) {
            return false;
        }
        return left.equals(right);
    }

    private static boolean isUuid(String value) {
        if (value == null || value.length() != 36) {
            return false;
        }
        try {
            java.util.UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private record ValidatedSku(String skuId, String skuCode, String specJson, long priceCents,
                                long costCents, Boolean active) {
    }

    private record ValidatedCreate(String spuCode, String categoryId, String title, String brand,
                                   String description, String sellingPointsJson, String imagesJson,
                                   List<ValidatedSku> skus) {
    }
}
