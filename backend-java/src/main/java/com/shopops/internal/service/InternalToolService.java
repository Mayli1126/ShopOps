package com.shopops.internal.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.shopops.ad.dto.AdFindingResponse;
import com.shopops.ad.repository.AdCampaignRepository;
import com.shopops.ad.repository.AdFindingRepository;
import com.shopops.ad.repository.AdRows.AdCampaignRow;
import com.shopops.ad.repository.AdRows.AdFindingRow;
import com.shopops.ad.service.AdFindingService;
import com.shopops.ad.service.AdImportService;
import com.shopops.ad.service.AdMetricsService;
import com.shopops.anomaly.dto.AnomalyPlanRequest;
import com.shopops.anomaly.dto.AnomalyReasonRequest;
import com.shopops.anomaly.dto.AnomalyTicketResponse;
import com.shopops.anomaly.repository.AnomalyRepository;
import com.shopops.anomaly.service.AnomalyScanService;
import com.shopops.anomaly.service.AnomalyService;
import com.shopops.anomaly.service.AnomalyVerificationService;
import com.shopops.approval.dto.ActionProposalRequest;
import com.shopops.approval.dto.ActionProposalResponse;
import com.shopops.approval.service.ActionProposalService;
import com.shopops.authz.StoreAuthzService;
import com.shopops.authz.StoreMembership;
import com.shopops.authz.StoreRole;
import com.shopops.catalog.dto.OpsProductDetailResponse;
import com.shopops.catalog.repository.CatalogCategoryRepository;
import com.shopops.catalog.repository.CatalogRows.OpsProductRow;
import com.shopops.catalog.repository.CatalogRows.OpsSkuRow;
import com.shopops.catalog.repository.CatalogRows.ProductVersionRow;
import com.shopops.catalog.repository.OpsProductRepository;
import com.shopops.catalog.service.OpsProductService;
import com.shopops.catalog.service.ProductComplianceService;
import com.shopops.catalog.service.ProductSnapshotSupport;
import com.shopops.catalog.service.ProductSnapshotSupport.Subject;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.common.json.JsonCanonicalizer;
import com.shopops.common.security.StoreContext;
import com.shopops.common.security.StoreContextHolder;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.web.PageQuery;
import com.shopops.inventory.dto.InventoryResponse;
import com.shopops.inventory.repository.InventoryRepository;
import com.shopops.inventory.repository.InventoryRows.InventoryRow;
import com.shopops.inventory.service.InventoryMetricsService;
import com.shopops.inventory.service.InventoryMetricsService.AlertSpec;
import com.shopops.inventory.service.InventoryMetricsService.Metrics;
import com.shopops.inventory.service.InventoryService;
import com.shopops.inventory.service.PurchaseOrderService;
import com.shopops.inventory.service.SalesTrendService;
import com.shopops.internal.dto.ToolInvokeRequest;
import com.shopops.internal.dto.ToolInvokeResult;
import com.shopops.internal.security.DelegationPrincipal;
import com.shopops.internal.tools.ToolDefinition;
import com.shopops.internal.tools.ToolInputValidator;
import com.shopops.internal.tools.ToolRegistry;
import com.shopops.logistics.dto.LogisticsResponse;
import com.shopops.logistics.service.LogisticsQueryService;
import com.shopops.order.dto.OrderItemResponse;
import com.shopops.order.dto.OrderResponse;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderItemRow;
import com.shopops.order.service.OrderService;
import com.shopops.promotion.dto.CouponCreateRequest;
import com.shopops.promotion.dto.CouponResponse;
import com.shopops.promotion.dto.FlashSaleActivityResponse;
import com.shopops.promotion.dto.FlashSaleCreateRequest;
import com.shopops.promotion.dto.FlashSaleItemInput;
import com.shopops.promotion.service.CouponService;
import com.shopops.promotion.service.FlashSaleService;
import com.shopops.promotion.service.PromotionRiskService;
import com.shopops.support.dto.SupportMessageResponse;
import com.shopops.support.dto.SupportReasonRequest;
import com.shopops.support.dto.SupportTicketResponse;
import com.shopops.support.repository.SupportRows.TicketRow;
import com.shopops.support.repository.SupportTicketRepository;
import com.shopops.support.service.OpsSupportTicketService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Java handler for all 59 JAVA tools: authz, schema validation, idempotency, audit, dispatch. */
@Service
public class InternalToolService {
    private static final Logger log = LoggerFactory.getLogger(InternalToolService.class);
    private static final Set<String> REJECTED_CODES = Set.of(
            "FORBIDDEN", "CROSS_STORE_ACCESS", "APPROVAL_REQUIRED", "CONFIRMATION_REQUIRED",
            "SELF_APPROVAL_FORBIDDEN");

    private final ToolRegistry registry;
    private final ToolInputValidator validator;
    private final StoreAuthzService authzService;
    private final SecurityAuditService securityAuditService;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final ActionProposalService actionProposalService;
    private final OpsSupport support;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final OpsProductService productService;
    private final OpsProductRepository productRepository;
    private final CatalogCategoryRepository categoryRepository;
    private final ProductComplianceService complianceService;
    private final ProductSnapshotSupport snapshotSupport;
    private final InventoryService inventoryService;
    private final InventoryRepository inventoryRepository;
    private final InventoryMetricsService inventoryMetricsService;
    private final SalesTrendService salesTrendService;
    private final PurchaseOrderService purchaseOrderService;
    private final OrderService orderService;
    private final OrderRepository orderRepository;
    private final LogisticsQueryService logisticsQueryService;
    private final OpsSupportTicketService supportTicketService;
    private final SupportTicketRepository supportTicketRepository;
    private final AnomalyService anomalyService;
    private final AnomalyScanService anomalyScanService;
    private final AnomalyRepository anomalyRepository;
    private final AnomalyVerificationService anomalyVerificationService;
    private final AdCampaignRepository adCampaignRepository;
    private final AdFindingRepository adFindingRepository;
    private final AdFindingService adFindingService;
    private final AdMetricsService adMetricsService;
    private final AdImportService adImportService;
    private final CouponService couponService;
    private final FlashSaleService flashSaleService;
    private final PromotionRiskService promotionRiskService;

    public InternalToolService(ToolRegistry registry, ToolInputValidator validator,
                               StoreAuthzService authzService,
                               SecurityAuditService securityAuditService,
                               HttpIdempotencyCoordinator idempotencyCoordinator,
                               ActionProposalService actionProposalService,
                               OpsSupport support, ObjectMapper objectMapper,
                               JdbcTemplate jdbcTemplate, OpsProductService productService,
                               OpsProductRepository productRepository,
                               CatalogCategoryRepository categoryRepository,
                               ProductComplianceService complianceService,
                               ProductSnapshotSupport snapshotSupport,
                               InventoryService inventoryService,
                               InventoryRepository inventoryRepository,
                               InventoryMetricsService inventoryMetricsService,
                               SalesTrendService salesTrendService,
                               PurchaseOrderService purchaseOrderService,
                               OrderService orderService, OrderRepository orderRepository,
                               LogisticsQueryService logisticsQueryService,
                               OpsSupportTicketService supportTicketService,
                               SupportTicketRepository supportTicketRepository,
                               AnomalyService anomalyService, AnomalyScanService anomalyScanService,
                               AnomalyRepository anomalyRepository,
                               AnomalyVerificationService anomalyVerificationService,
                               AdCampaignRepository adCampaignRepository,
                               AdFindingRepository adFindingRepository,
                               AdFindingService adFindingService, AdMetricsService adMetricsService,
                               AdImportService adImportService, CouponService couponService,
                               FlashSaleService flashSaleService,
                               PromotionRiskService promotionRiskService) {
        this.registry = registry;
        this.validator = validator;
        this.authzService = authzService;
        this.securityAuditService = securityAuditService;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.actionProposalService = actionProposalService;
        this.support = support;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.productService = productService;
        this.productRepository = productRepository;
        this.categoryRepository = categoryRepository;
        this.complianceService = complianceService;
        this.snapshotSupport = snapshotSupport;
        this.inventoryService = inventoryService;
        this.inventoryRepository = inventoryRepository;
        this.inventoryMetricsService = inventoryMetricsService;
        this.salesTrendService = salesTrendService;
        this.purchaseOrderService = purchaseOrderService;
        this.orderService = orderService;
        this.orderRepository = orderRepository;
        this.logisticsQueryService = logisticsQueryService;
        this.supportTicketService = supportTicketService;
        this.supportTicketRepository = supportTicketRepository;
        this.anomalyService = anomalyService;
        this.anomalyScanService = anomalyScanService;
        this.anomalyRepository = anomalyRepository;
        this.anomalyVerificationService = anomalyVerificationService;
        this.adCampaignRepository = adCampaignRepository;
        this.adFindingRepository = adFindingRepository;
        this.adFindingService = adFindingService;
        this.adMetricsService = adMetricsService;
        this.adImportService = adImportService;
        this.couponService = couponService;
        this.flashSaleService = flashSaleService;
        this.promotionRiskService = promotionRiskService;
    }

    public ToolInvokeResult invoke(DelegationPrincipal principal, ToolInvokeRequest request) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        String runId = request.runId();
        if (runId == null || !OpsSupport.isUuid(runId) || !principal.runId().equals(runId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "运行标识不匹配");
        }
        StoreMembership membership = authzService
                .findActiveMembership(principal.userId(), principal.storeId())
                .orElseThrow(() -> {
                    securityAuditService.recordAccessDenied(principal.storeId(), principal.userId(),
                            SecurityAuditService.SOURCE_OPS_API, "TOOL_ACCESS_DENIED",
                            "not_active_member", "/api/internal/tools/invoke");
                    return new ApiException(ErrorCode.FORBIDDEN, "用户不是店铺 ACTIVE 成员");
                });
        ToolDefinition def = registry.find(request.toolName())
                .filter(ToolDefinition::javaHandler)
                .orElseThrow(() -> new ApiException(ErrorCode.TOOL_NOT_FOUND, "工具未在本服务处理"));
        long startNanos = System.nanoTime();
        JsonNode args;
        try {
            args = validator.validateOrThrow(def.inputSchema(), request.args());
        } catch (ApiException ex) {
            ToolInvokeResult result = failedFor(def, "VALIDATION_ERROR", ex.getMessage());
            audit(principal, request, def, result, durationMs(startNanos), false, "TOOL_INVALID_ARGS");
            return result;
        }
        List<StoreRole> required = def.requiredRoles().stream().map(StoreRole::from).toList();
        if (!authzService.hasAnyRole(principal.userId(), principal.storeId(), required)) {
            ToolInvokeResult result = rejectedFor(def, "FORBIDDEN", "当前角色无权调用该工具");
            audit(principal, request, def, result, durationMs(startNanos), false, "TOOL_REJECTED");
            return result;
        }
        StoreContext previous = StoreContextHolder.get();
        StoreContextHolder.set(new StoreContext(principal.userId(), principal.storeId(),
                membership.role(), "NONE"));
        try {
            boolean write = def.idempotencyRequired() || "write".equals(def.accessType());
            if (!write) {
                ToolInvokeResult result = executeSafely(def, args, principal, request);
                audit(principal, request, def, result, durationMs(startNanos), false, "TOOL_INVOKED");
                return result;
            }
            return invokeWrite(def, args, principal, request, startNanos);
        } finally {
            if (previous == null) {
                StoreContextHolder.clear();
            } else {
                StoreContextHolder.set(previous);
            }
        }
    }

    private ToolInvokeResult invokeWrite(ToolDefinition def, JsonNode args,
                                         DelegationPrincipal principal, ToolInvokeRequest request,
                                         long startNanos) {
        if (request.idempotencyKey() == null || request.idempotencyKey().isBlank()) {
            ToolInvokeResult result = failedFor(def, "VALIDATION_ERROR", "idempotency_key 不能为空");
            audit(principal, request, def, result, durationMs(startNanos), false, "TOOL_INVALID_ARGS");
            return result;
        }
        String rawKey = request.idempotencyKey().trim();
        String key = rawKey.length() >= 8 && rawKey.length() <= 128
                ? rawKey : "sha256:" + JsonCanonicalizer.sha256Hex(rawKey);
        String scope = ("INTERNAL_TOOL:" + principal.storeId() + ":" + principal.userId());
        if (scope.length() > 128) {
            scope = "INTERNAL_TOOL:" + JsonCanonicalizer.sha256Hex(
                    principal.storeId() + ":" + principal.userId()).substring(0, 80);
        }
        String requestHash = requestHash(def.name(), args, request);
        HttpIdempotencyCoordinator.Claim claim;
        try {
            claim = idempotencyCoordinator.claim(principal.storeId(), scope, key, requestHash,
                    "TOOL_CALL");
        } catch (ApiException ex) {
            ToolInvokeResult result = mapApiException(def, ex);
            audit(principal, request, def, result, durationMs(startNanos), false, "TOOL_FAILED_CALL");
            return result;
        }
        if (claim.replay()) {
            ToolInvokeResult replay = parseReplay(def, claim.responseBodyJson());
            audit(principal, request, def, replay, durationMs(startNanos), true, "TOOL_INVOKED");
            return replay;
        }
        ToolInvokeResult result;
        try {
            result = executeSafely(def, args, principal, request);
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, key);
            throw ex;
        }
        boolean retryableFailure = "FAILED".equals(result.status())
                && ("TOOL_FAILED".equals(result.errorCode())
                || "TOOL_TIMEOUT".equals(result.errorCode()));
        if (retryableFailure) {
            idempotencyCoordinator.fail(scope, key);
        } else {
            String resourceId = isUuid(result.approvalId()) ? result.approvalId() : null;
            idempotencyCoordinator.complete(scope, key, 200, result, "TOOL_CALL", resourceId);
        }
        audit(principal, request, def, result, durationMs(startNanos), false,
                "TOOL_INVOKED");
        return result;
    }

    private ToolInvokeResult executeSafely(ToolDefinition def, JsonNode args,
                                           DelegationPrincipal principal,
                                           ToolInvokeRequest request) {
        try {
            ToolInvokeResult result = dispatch(def, args, principal, request);
            return outputCompatible(def, result);
        } catch (ApiException ex) {
            return mapApiException(def, ex);
        } catch (RuntimeException ex) {
            log.warn("Tool {} failed unexpectedly: {}", def.name(), ex.getClass().getSimpleName());
            return failedFor(def, "TOOL_FAILED", ErrorCode.TOOL_FAILED.description());
        }
    }

    private ToolInvokeResult dispatch(ToolDefinition def, JsonNode args,
                                      DelegationPrincipal principal, ToolInvokeRequest request) {
        String userId = principal.userId();
        String storeId = principal.storeId();
        String tool = def.name();
        if ("HITL".equals(hitlGroup(def))) {
            return propose(def, args, userId, storeId, request);
        }
        return switch (tool) {
            case "get_product" -> ToolInvokeResult.ok(toMap(productService.getProduct(
                    text(args, "product_id"))), "OK");
            case "list_products" -> ToolInvokeResult.ok(toMap(productService.listProducts(
                    optText(args, "status"), optText(args, "category_id"),
                    optText(args, "keyword"), optInt(args, "page"), optInt(args, "page_size"),
                    optText(args, "sort"))), "OK");
            case "check_product_compliance" -> ToolInvokeResult.ok(
                    checkProductCompliance(userId, storeId, args), "OK");
            case "list_low_stock_products" -> ToolInvokeResult.ok(
                    listLowStockProducts(userId, storeId, args), "OK");
            case "get_sales_trend" -> ToolInvokeResult.ok(salesTrendService.trend(userId, storeId,
                    text(args, "sku_id"), optInt(args, "days"), optText(args, "from"),
                    optText(args, "to")), "OK");
            case "get_inventory_forecast" -> ToolInvokeResult.ok(
                    inventoryForecast(userId, storeId, args), "OK");
            case "get_inventory" -> ToolInvokeResult.ok(fetchInventory(userId, storeId, args), "OK");
            case "list_purchase_orders" -> ToolInvokeResult.ok(toMap(
                    purchaseOrderService.listPurchaseOrders(userId, storeId,
                            optText(args, "status"), optText(args, "sku_id"), optInt(args, "page"),
                            optInt(args, "page_size"), optText(args, "sort"))), "OK");
            case "query_ad_performance" -> ToolInvokeResult.ok(adMetricsService.performance(
                    userId, storeId, text(args, "from"), text(args, "to"),
                    optText(args, "campaign_id"), optText(args, "product_id"),
                    joinStringArray(args.get("metrics"))), "OK");
            case "find_low_roas_campaigns" -> ToolInvokeResult.ok(
                    findLowRoasCampaigns(userId, storeId, args), "OK");
            case "explain_ad_anomaly" -> ToolInvokeResult.ok(
                    explainAdAnomaly(userId, storeId, args), "OK");
            case "get_ad_import_status" -> ToolInvokeResult.ok(
                    toMap(adImportService.get(userId, storeId, text(args, "batch_id"))), "OK");
            case "get_order_detail" -> ToolInvokeResult.ok(
                    toMap(orderService.getStoreOrder(userId, storeId, text(args, "order_id"))), "OK");
            case "get_logistics_status" -> ToolInvokeResult.ok(
                    getLogisticsStatus(userId, storeId, args), "OK");
            case "list_support_tickets" -> ToolInvokeResult.ok(toMap(
                    supportTicketService.list(userId, storeId, optText(args, "status"),
                            null, null, optInt(args, "page"), optInt(args, "page_size"),
                            optText(args, "sort"))),
                    "OK");
            case "get_support_ticket" -> ToolInvokeResult.ok(toMap(
                    supportTicketService.detail(userId, storeId, text(args, "ticket_id"))), "OK");
            case "draft_customer_reply" -> ToolInvokeResult.ok(draftReply(
                    userId, storeId, principal.runId(), args), "OK");
            case "list_anomaly_tickets" -> ToolInvokeResult.ok(toMap(anomalyService.list(
                    userId, storeId, null, null, optText(args, "status"),
                    optText(args, "anomaly_type"), optText(args, "risk_level"),
                    optText(args, "priority"), optInt(args, "page"),
                    optInt(args, "page_size"), optText(args, "sort"))), "OK");
            case "get_anomaly_context" -> ToolInvokeResult.ok(
                    anomalyContext(userId, storeId, args), "OK");
            case "verify_anomaly_result" -> ToolInvokeResult.ok(
                    anomalyVerificationService.verify(userId, storeId, text(args, "anomaly_id")),
                    "OK");
            case "save_anomaly_plan" -> ToolInvokeResult.ok(toMap(anomalyService.savePlan(
                    userId, storeId, text(args, "anomaly_id"),
                    new AnomalyPlanRequest(args.get("plan_json")))), "OK");
            case "close_anomaly" -> ToolInvokeResult.ok(closeAnomaly(userId, storeId, args), "OK");
            case "list_flash_sale_candidates" -> ToolInvokeResult.ok(
                    listFlashSaleCandidates(storeId, args), "OK");
            case "get_flash_sale_performance" -> ToolInvokeResult.ok(
                    flashSalePerformance(userId, storeId, args), "OK");
            case "create_flash_sale_plan" -> ToolInvokeResult.ok(toMap(
                    flashSaleService.create(userId, storeId, flashSaleRequest(args))), "OK");
            case "analyze_coupon_performance" -> ToolInvokeResult.ok(
                    couponPerformance(userId, storeId, args), "OK");
            case "create_coupon_plan" -> ToolInvokeResult.ok(toMap(
                    couponService.create(userId, storeId, couponRequest(args))), "OK");
            case "check_promotion_risk" -> ToolInvokeResult.ok(promotionRiskService.risk(
                    userId, storeId, optText(args, "activity_id"), optText(args, "coupon_id"),
                    optText(args, "sku_id")), "OK");
            case "transfer_to_human" -> ToolInvokeResult.ok(toMap(supportTicketService.transfer(
                    userId, storeId, text(args, "ticket_id"),
                    new SupportReasonRequest(text(args, "reason")))), "OK");
            case "scan_order_anomalies" -> ToolInvokeResult.ok(toMap(anomalyScanService.scan(
                    userId, storeId, optText(args, "scope"))), "OK");
            default -> throw new ApiException(ErrorCode.TOOL_NOT_FOUND, "工具未在本服务处理");
        };
    }

    private String hitlGroup(ToolDefinition def) {
        return def.actionType() != null && ("APPROVAL".equals(def.hitlMode())
                || "CONFIRMATION".equals(def.hitlMode())) ? "HITL" : "NONE";
    }

    // ------------------------------------------------------------------ read tools

    private Map<String, Object> checkProductCompliance(String userId, String storeId,
                                                       JsonNode args) {
        support.requireRead(userId, storeId);
        String productId = OpsSupport.requireUuid(text(args, "product_id"), "product_id");
        OpsProductRow product = productRepository.findProductById(productId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "商品不存在"));
        if (!storeId.equals(product.storeId())) {
            support.crossStore(userId, product.storeId(), "product_belongs_to_other_store",
                    "/api/internal/tools/invoke");
        }
        Integer versionNo = optInt(args, "version_no");
        Subject subject;
        int checkedVersion;
        if (versionNo != null) {
            ProductVersionRow version = productRepository.findVersion(productId, versionNo)
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "商品版本不存在"));
            subject = snapshotSupport.fromSnapshot(productId, storeId,
                    snapshotSupport.readObject(version.snapshotJson()));
            checkedVersion = versionNo;
        } else {
            subject = snapshotSupport.fromProduct(product,
                    productRepository.listOpsSkus(storeId, productId));
            checkedVersion = product.currentVersionNo();
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        ProductComplianceService.Evaluation evaluation = complianceService.evaluate(
                storeId, subject, now);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("product_id", productId);
        result.put("version_no", checkedVersion);
        result.put("status", evaluation.status());
        result.put("compliant", "PASS".equals(evaluation.status()));
        result.put("issues", evaluation.issues());
        result.put("checker_version", evaluation.checkerVersion());
        result.put("checked_at", OpsSupport.instant(evaluation.checkedAt()));
        result.put("read_only", true);
        return result;
    }

    private Map<String, Object> listLowStockProducts(String userId, String storeId, JsonNode args) {
        support.requireRead(userId, storeId);
        Integer threshold = optInt(args, "threshold");
        if (threshold != null && threshold < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "threshold 不能为负");
        }
        PageQuery page = OpsSupport.validatePage(optInt(args, "page"), optInt(args, "page_size"));
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        List<Map<String, Object>> matched = new ArrayList<>();
        for (InventoryRow row : inventoryRepository.listAllInventory(storeId)) {
            Metrics metrics = inventoryMetricsService.compute(storeId, row, now);
            List<AlertSpec> alerts = inventoryMetricsService.evaluateAlerts(metrics);
            List<String> alertTypes = alerts.stream().map(AlertSpec::alertType).toList();
            long available = row.onHand() - row.reserved() - row.locked();
            boolean low = threshold != null
                    ? available < threshold
                    : alertTypes.contains("OUT_OF_STOCK") || alertTypes.contains("LOW_STOCK")
                    || alertTypes.contains("STOCKOUT_SOON");
            if (!low) {
                continue;
            }
            Map<String, Object> item = inventoryMap(row, metrics, alertTypes);
            item.put("threshold", threshold);
            matched.add(item);
        }
        int from = (int) Math.min((long) page.offset(), matched.size());
        int to = Math.min(matched.size(), from + page.pageSize());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", new ArrayList<>(matched.subList(from, to)));
        result.put("total", matched.size());
        result.put("page", page.page());
        result.put("page_size", page.pageSize());
        result.put("threshold", threshold);
        result.put("threshold_basis", threshold == null ? "POLICY_ALERTS" : "PARAMETER");
        return result;
    }

    private Map<String, Object> inventoryForecast(String userId, String storeId, JsonNode args) {
        support.requireRead(userId, storeId);
        String skuId = OpsSupport.requireUuid(text(args, "sku_id"), "sku_id");
        Integer safety = optInt(args, "safety_stock");
        Integer lead = optInt(args, "lead_time_days");
        Integer cover = optInt(args, "safety_cover_days");
        InventoryRow row = inventoryRepository.findBySku(storeId, skuId).orElseGet(() -> {
            InventoryRow any = inventoryRepository.findAnyBySku(skuId).orElse(null);
            if (any != null && !storeId.equals(any.storeId())) {
                support.crossStore(userId, any.storeId(), "inventory_belongs_to_other_store",
                        "/api/internal/tools/invoke");
            }
            throw new ApiException(ErrorCode.NOT_FOUND, "库存不存在");
        });
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        Metrics metrics = inventoryMetricsService.compute(storeId, row, now, safety, lead, cover);
        if (metrics.inconsistent()) {
            throw new ApiException(ErrorCode.INVENTORY_INCONSISTENT,
                    ErrorCode.INVENTORY_INCONSISTENT.description());
        }
        Map<String, Object> result = inventoryMap(row, metrics, List.of());
        result.put("overrides", overrideMap(args));
        result.put("read_only", true);
        result.put("evidence", metrics.evidence());
        return result;
    }

    private Map<String, Object> fetchInventory(String userId, String storeId, JsonNode args) {
        String skuId = optText(args, "sku_id");
        if (skuId != null) {
            InventoryResponse response = inventoryService.getInventory(userId, storeId, skuId);
            return toMap(response);
        }
        return toMap(inventoryService.listInventory(userId, storeId, null, optText(args, "alert_type"),
                optInt(args, "page"), optInt(args, "page_size"), optText(args, "sort")));
    }

    private Map<String, Object> findLowRoasCampaigns(String userId, String storeId, JsonNode args) {
        support.requireRead(userId, storeId);
        BigDecimal targetOverride = args.has("target_roas") && args.get("target_roas").isNumber()
                ? args.get("target_roas").decimalValue() : null;
        String from = optText(args, "from");
        String to = optText(args, "to");
        PageQuery page = OpsSupport.validatePage(optInt(args, "page"), optInt(args, "page_size"));
        List<Map<String, Object>> matched = new ArrayList<>();
        for (AdCampaignRow campaign : adCampaignRepository.listAll(storeId)) {
            Map<String, Object> performance = adMetricsService.performance(userId, storeId,
                    from, to, campaign.id(), null, null);
            @SuppressWarnings("unchecked")
            Map<String, Object> summary = (Map<String, Object>) performance.get("summary");
            Object roasObj = summary.get("roas");
            if (!(roasObj instanceof Number roasNumber)) {
                continue;
            }
            BigDecimal threshold = targetOverride != null ? targetOverride : campaign.targetRoas();
            if (threshold == null) {
                continue;
            }
            if (roasNumber.doubleValue() >= threshold.doubleValue()) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("campaign_id", campaign.id());
            item.put("name", campaign.name());
            item.put("product_id", campaign.productId());
            item.put("campaign", toMap(campaign));
            item.put("metrics_summary", summary);
            item.put("roas", roasNumber.doubleValue());
            item.put("target_roas", threshold);
            item.put("basis", targetOverride != null ? "REQUEST_TARGET_ROAS" : "CAMPAIGN_TARGET_ROAS");
            matched.add(item);
        }
        int fromIdx = (int) Math.min((long) page.offset(), matched.size());
        int toIdx = Math.min(matched.size(), fromIdx + page.pageSize());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", new ArrayList<>(matched.subList(fromIdx, toIdx)));
        result.put("total", matched.size());
        result.put("page", page.page());
        result.put("page_size", page.pageSize());
        result.put("target_roas", targetOverride);
        result.put("from", from);
        result.put("to", to);
        return result;
    }

    private Map<String, Object> explainAdAnomaly(String userId, String storeId, JsonNode args) {
        support.requireRead(userId, storeId);
        String findingId = optText(args, "finding_id");
        String campaignId = optText(args, "campaign_id");
        if (findingId != null) {
            OpsSupport.requireUuid(findingId, "finding_id");
            AdFindingRow finding = adFindingRepository.findById(findingId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "广告异常发现不存在"));
            if (!storeId.equals(finding.storeId())) {
                support.crossStore(userId, finding.storeId(), "ad_finding_belongs_to_other_store",
                        "/api/internal/tools/invoke");
            }
            AdCampaignRow campaign = adCampaignRepository.findById(finding.campaignId())
                    .orElse(null);
            if (campaign != null && !storeId.equals(campaign.storeId())) {
                support.crossStore(userId, campaign.storeId(), "campaign_belongs_to_other_store",
                        "/api/internal/tools/invoke");
            }
            Map<String, Object> findingMap = toMap(finding);
            JsonNode evidence = readJsonObject(finding.evidenceJson());
            findingMap.put("evidence_json", evidence);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("finding", findingMap);
            result.put("finding_id", finding.id());
            result.put("campaign_id", finding.campaignId());
            result.put("anomaly_type", finding.anomalyType());
            result.put("severity", finding.severity());
            result.put("stat_date", finding.statDate() == null ? null : finding.statDate().toString());
            result.put("evidence", evidence);
            if (campaign != null) {
                result.put("campaign", toMap(campaign));
                result.put("metrics_summary", adMetricsService.summaryForCampaign(storeId,
                        campaign.id()));
            }
            return result;
        }
        if (campaignId == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "campaign_id 或 finding_id 必须提供");
        }
        OpsSupport.requireUuid(campaignId, "campaign_id");
        AdCampaignRow campaign = adCampaignRepository.findById(campaignId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "广告活动不存在"));
        if (!storeId.equals(campaign.storeId())) {
            support.crossStore(userId, campaign.storeId(), "campaign_belongs_to_other_store",
                    "/api/internal/tools/invoke");
        }
        List<AdFindingResponse> findings = adFindingService.listByCampaign(storeId, campaignId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("campaign", toMap(campaign));
        result.put("campaign_id", campaignId);
        result.put("findings", findings);
        result.put("finding_count", findings.size());
        result.put("metrics_summary", adMetricsService.summaryForCampaign(storeId, campaignId));
        return result;
    }

    private Map<String, Object> getLogisticsStatus(String userId, String storeId, JsonNode args) {
        String orderId = optText(args, "order_id");
        String trackingNo = optText(args, "tracking_no");
        if (orderId != null) {
            LogisticsResponse response = logisticsQueryService.getForStore(userId, storeId, orderId);
            Map<String, Object> data = toMap(response);
            data.put("related_shipments", relatedShipments(storeId, orderId));
            return data;
        }
        if (trackingNo == null || trackingNo.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "order_id 或 tracking_no 必须提供");
        }
        LogisticsResponse response = logisticsQueryService
                .getForStoreByTrackingNo(userId, storeId, trackingNo).orElseThrow(() ->
                        new ApiException(ErrorCode.NOT_FOUND, "物流单不存在"));
        return toMap(response);
    }

    private List<Map<String, Object>> relatedShipments(String storeId, String orderId) {
        return jdbcTemplate.query(
                "SELECT id, shipment_type, reshipment_id, tracking_no, carrier, status, "
                        + "shipped_at, delivered_at, version FROM logistics "
                        + "WHERE store_id = ? AND order_id = ? ORDER BY created_at ASC, id ASC",
                (rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("shipment_type", rs.getString("shipment_type"));
                    row.put("reshipment_id", rs.getString("reshipment_id"));
                    row.put("tracking_no", rs.getString("tracking_no"));
                    row.put("carrier", rs.getString("carrier"));
                    row.put("status", rs.getString("status"));
                    row.put("shipped_at", instant(rs.getTimestamp("shipped_at")));
                    row.put("delivered_at", instant(rs.getTimestamp("delivered_at")));
                    row.put("version", rs.getLong("version"));
                    return row;
                }, storeId, orderId);
    }

    private Map<String, Object> draftReply(String userId, String storeId, String runId,
                                           JsonNode args) {
        SupportMessageResponse response = supportTicketService.draftReply(userId, storeId,
                text(args, "ticket_id"), text(args, "content"), args.get("citations_json"), runId,
                SecurityAuditService.SOURCE_OPS_API);
        return toMap(response);
    }

    private Map<String, Object> anomalyContext(String userId, String storeId, JsonNode args) {
        String anomalyId = text(args, "anomaly_id");
        AnomalyTicketResponse anomaly = anomalyService.detail(userId, storeId, anomalyId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("anomaly", toMap(anomaly));
        data.put("anomaly_id", anomaly.id());
        data.put("anomaly_type", anomaly.anomalyType());
        data.put("scope_type", anomaly.scopeType());
        data.put("scope_id", anomaly.scopeId());
        if (anomaly.orderId() != null) {
            data.put("order_id", anomaly.orderId());
        }
        data.put("ticket_status", anomaly.status());
        List<String> missing = new ArrayList<>();
        Map<String, Object> orderMap = null;
        List<Object> payments = new ArrayList<>();
        List<Object> refunds = new ArrayList<>();
        List<Map<String, Object>> inventory = new ArrayList<>();
        Map<String, Object> logisticsMap = null;
        List<Map<String, Object>> tickets = new ArrayList<>();
        if (anomaly.orderId() != null) {
            try {
                OrderResponse order = orderService.getStoreOrder(userId, storeId, anomaly.orderId());
                orderMap = toMap(order);
                if (orderMap.get("payments") instanceof List<?> paymentList) {
                    payments.addAll(paymentList);
                }
                if (orderMap.get("refunds") instanceof List<?> refundList) {
                    refunds.addAll(refundList);
                }
                Set<String> skuIds = new LinkedHashSet<>();
                for (OrderItemResponse item : order.items()) {
                    if (item.skuId() != null) {
                        skuIds.add(item.skuId());
                    }
                }
                LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
                for (String skuId : skuIds) {
                    InventoryRow row = inventoryRepository.findBySku(storeId, skuId).orElse(null);
                    if (row == null) {
                        missing.add("inventory:" + skuId);
                        continue;
                    }
                    Metrics metrics = inventoryMetricsService.compute(storeId, row, now);
                    inventory.add(inventoryMap(row, metrics, List.of()));
                }
                try {
                    logisticsMap = toMap(logisticsQueryService.getForStore(userId, storeId,
                            anomaly.orderId()));
                } catch (ApiException ex) {
                    if (ex.getErrorCode() != ErrorCode.NOT_FOUND) {
                        throw ex;
                    }
                    missing.add("logistics");
                }
                for (TicketRow ticket : supportTicketRepository.list(storeId, null, null, null,
                        null, "-created_at", 100, 0)) {
                    if (anomaly.orderId().equals(ticket.orderId())) {
                        tickets.add(toMap(ticket));
                    }
                }
            } catch (ApiException ex) {
                if (ex.getErrorCode() != ErrorCode.NOT_FOUND) {
                    throw ex;
                }
                missing.add("order");
            }
        }
        data.put("order", orderMap);
        data.put("payments", payments);
        data.put("refunds", refunds);
        data.put("inventory", inventory);
        data.put("logistics", logisticsMap);
        data.put("support_tickets", tickets);
        data.put("missing_context", missing);
        data.put("generated_at", OpsSupport.instant(LocalDateTime.now(ZoneOffset.UTC)));
        return data;
    }

    private Map<String, Object> closeAnomaly(String userId, String storeId, JsonNode args) {
        String anomalyId = text(args, "anomaly_id");
        String reason = optText(args, "reason");
        if (reason == null || reason.trim().isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "人工原因不能为空",
                    Map.of("field", "reason"));
        }
        Map<String, Object> verification = anomalyVerificationService.verify(userId, storeId,
                anomalyId);
        Map<String, Object> response = toMap(anomalyService.close(userId, storeId, anomalyId,
                new AnomalyReasonRequest(reason)));
        response.put("verification_verified", verification.get("verified"));
        response.put("verification_result", verification.get("result"));
        return response;
    }

    private Map<String, Object> listFlashSaleCandidates(String storeId, JsonNode args) {
        PageQuery page = OpsSupport.validatePage(optInt(args, "page"), optInt(args, "page_size"));
        List<String> categoryIds = null;
        String categoryId = optText(args, "category_id");
        if (categoryId != null) {
            OpsSupport.requireUuid(categoryId, "category_id");
            Set<String> subtree = categoryRepository.resolveSubtreeIds(categoryId);
            if (subtree.isEmpty()) {
                Map<String, Object> empty = new LinkedHashMap<>();
                empty.put("items", List.of());
                empty.put("total", 0);
                empty.put("page", page.page());
                empty.put("page_size", page.pageSize());
                return empty;
            }
            categoryIds = List.copyOf(subtree);
        }
        String keyword = optText(args, "keyword");
        long total = productRepository.countOpsProducts(storeId, "ONLINE", categoryIds, keyword);
        List<Map<String, Object>> items = new ArrayList<>();
        for (OpsProductRow product : productRepository.listOpsProducts(storeId, "ONLINE",
                categoryIds, keyword, "-created_at", page.pageSize(), page.offset())) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("product_id", product.id());
            item.put("spu_code", product.spuCode());
            item.put("category_id", product.categoryId());
            item.put("title", product.title());
            item.put("brand", product.brand());
            item.put("status", product.status());
            item.put("min_price_cents", product.minPriceCents());
            List<Map<String, Object>> skus = new ArrayList<>();
            for (OpsSkuRow sku : productRepository.listOpsSkus(storeId, product.id())) {
                if (!"ACTIVE".equals(sku.status())) {
                    continue;
                }
                long onHand = sku.onHand() == null ? 0 : sku.onHand();
                long reserved = sku.reserved() == null ? 0 : sku.reserved();
                long locked = sku.locked() == null ? 0 : sku.locked();
                Map<String, Object> skuMap = new LinkedHashMap<>();
                skuMap.put("sku_id", sku.id());
                skuMap.put("sku_code", sku.skuCode());
                skuMap.put("spec_json", snapshotSupport.readObject(sku.specJson()));
                skuMap.put("price_cents", sku.priceCents());
                skuMap.put("cost_cents", sku.costCents());
                skuMap.put("on_hand", onHand);
                skuMap.put("reserved", reserved);
                skuMap.put("locked", locked);
                skuMap.put("available", onHand - reserved - locked);
                skus.add(skuMap);
            }
            item.put("skus", skus);
            long totalAvailable = 0L;
            for (Map<String, Object> skuMap : skus) {
                totalAvailable += ((Number) skuMap.get("available")).longValue();
            }
            item.put("available_stock", totalAvailable);
            items.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", total);
        result.put("page", page.page());
        result.put("page_size", page.pageSize());
        return result;
    }

    private Map<String, Object> couponPerformance(String userId, String storeId, JsonNode args) {
        String couponId = text(args, "coupon_id");
        CouponResponse response = couponService.getOps(userId, storeId, couponId);
        String fromRaw = optText(args, "from");
        String toRaw = optText(args, "to");
        if ((fromRaw != null) != (toRaw != null)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "from 与 to 必须同时提供",
                    Map.of("field", fromRaw == null ? "from" : "to"));
        }
        LocalDateTime from = fromRaw == null ? null : OpsSupport.parseDateTime(fromRaw, "from");
        LocalDateTime to = toRaw == null ? null : OpsSupport.parseDateTime(toRaw, "to");
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "from 不能晚于 to",
                    Map.of("field", "from"));
        }
        Map<String, Object> data = toMap(response);
        data.put("coupon_id", couponId);
        data.put("range_statistics", couponRangeStats(storeId, couponId, from, to));
        return data;
    }

    private Map<String, Object> couponRangeStats(String storeId, String couponId,
                                                 LocalDateTime from, LocalDateTime to) {
        StringBuilder dateClause = new StringBuilder();
        List<Object> dateArgs = new ArrayList<>();
        if (from != null) {
            dateClause.append(" AND claimed_at >= ?");
            dateArgs.add(Timestamp.valueOf(from));
        }
        if (to != null) {
            dateClause.append(" AND claimed_at <= ?");
            dateArgs.add(Timestamp.valueOf(to));
        }
        List<Object> claimedArgs = new ArrayList<>();
        claimedArgs.add(couponId);
        claimedArgs.add(storeId);
        claimedArgs.addAll(dateArgs);
        Long claimed = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_coupons WHERE coupon_id = ? AND store_id = ?"
                        + dateClause, Long.class, claimedArgs.toArray());

        StringBuilder usageDate = new StringBuilder();
        List<Object> usageDateArgs = new ArrayList<>();
        if (from != null) {
            usageDate.append(" AND us.updated_at >= ?");
            usageDateArgs.add(Timestamp.valueOf(from));
        }
        if (to != null) {
            usageDate.append(" AND us.updated_at <= ?");
            usageDateArgs.add(Timestamp.valueOf(to));
        }
        List<Object> usageArgs = new ArrayList<>();
        usageArgs.add(couponId);
        usageArgs.add(storeId);
        usageArgs.addAll(usageDateArgs);
        Map<String, Object> usage = jdbcTemplate.queryForMap(
                "SELECT SUM(CASE WHEN us.status = 'USED' THEN 1 ELSE 0 END) AS used_count, "
                        + "SUM(CASE WHEN us.status = 'RETURNED' THEN 1 ELSE 0 END) AS returned_count, "
                        + "SUM(CASE WHEN us.status = 'RELEASED' THEN 1 ELSE 0 END) AS released_count, "
                        + "COALESCE(SUM(CASE WHEN us.status = 'USED' THEN us.discount_cents ELSE 0 END), 0) AS used_amount_cents, "
                        + "COALESCE(SUM(CASE WHEN us.status = 'RETURNED' THEN us.discount_cents ELSE 0 END), 0) AS returned_amount_cents "
                        + "FROM coupon_usages us JOIN user_coupons uc ON uc.id = us.user_coupon_id "
                        + "WHERE uc.coupon_id = ? AND us.store_id = ?" + usageDate,
                usageArgs.toArray());
        List<Object> gmvArgs = new ArrayList<>();
        gmvArgs.add(storeId);
        gmvArgs.add(couponId);
        String gmvDate = "";
        if (from != null) {
            gmvDate += " AND paid_at >= ?";
            gmvArgs.add(Timestamp.valueOf(from));
        }
        if (to != null) {
            gmvDate += " AND paid_at <= ?";
            gmvArgs.add(Timestamp.valueOf(to));
        }
        Long gmv = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(payable_cents), 0) FROM orders WHERE store_id = ? "
                        + "AND coupon_id = ? AND paid_at IS NOT NULL" + gmvDate,
                Long.class, gmvArgs.toArray());
        List<Object> refundArgs = new ArrayList<>();
        refundArgs.add(storeId);
        refundArgs.add(couponId);
        String refundDate = "";
        if (from != null) {
            refundDate += " AND COALESCE(r.completed_at, r.updated_at) >= ?";
            refundArgs.add(Timestamp.valueOf(from));
        }
        if (to != null) {
            refundDate += " AND COALESCE(r.completed_at, r.updated_at) <= ?";
            refundArgs.add(Timestamp.valueOf(to));
        }
        Map<String, Object> refunds = jdbcTemplate.queryForMap(
                "SELECT COUNT(*) AS refund_count, COALESCE(SUM(r.amount_cents), 0) AS refund_amount_cents "
                        + "FROM refunds r JOIN orders o ON o.id = r.order_id AND o.store_id = r.store_id "
                        + "WHERE r.store_id = ? AND o.coupon_id = ? AND r.status = 'SUCCEEDED'"
                        + refundDate, refundArgs.toArray());
        Map<String, Object> range = new LinkedHashMap<>();
        range.put("from", from == null ? null : OpsSupport.instant(from));
        range.put("to", to == null ? null : OpsSupport.instant(to));
        range.put("filter_basis", "CLAIMED_AT_USAGE_UPDATED_AT_PAID_AT_REFUND_COMPLETED_AT");
        range.put("claimed_count", claimed == null ? 0L : claimed);
        range.put("used_count", numberOrZero(usage.get("used_count")));
        range.put("returned_count", numberOrZero(usage.get("returned_count")));
        range.put("released_count", numberOrZero(usage.get("released_count")));
        range.put("used_amount_cents", numberOrZero(usage.get("used_amount_cents")));
        range.put("returned_amount_cents", numberOrZero(usage.get("returned_amount_cents")));
        range.put("discount_amount_cents", numberOrZero(usage.get("used_amount_cents"))
                + numberOrZero(usage.get("returned_amount_cents")));
        range.put("paid_gmv_cents", gmv == null ? 0L : gmv);
        range.put("refund_count", numberOrZero(refunds.get("refund_count")));
        range.put("refund_amount_cents", numberOrZero(refunds.get("refund_amount_cents")));
        return range;
    }

    private Map<String, Object> flashSalePerformance(String userId, String storeId,
                                                     JsonNode args) {
        String activityId = text(args, "activity_id");
        FlashSaleActivityResponse response = flashSaleService.getOps(userId, storeId, activityId);
        String fromRaw = optText(args, "from");
        String toRaw = optText(args, "to");
        if ((fromRaw != null) != (toRaw != null)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "from 与 to 必须同时提供",
                    Map.of("field", fromRaw == null ? "from" : "to"));
        }
        LocalDateTime from = fromRaw == null ? null : OpsSupport.parseDateTime(fromRaw, "from");
        LocalDateTime to = toRaw == null ? null : OpsSupport.parseDateTime(toRaw, "to");
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "from 不能晚于 to",
                    Map.of("field", "from"));
        }
        Map<String, Object> data = toMap(response);
        data.put("activity_id", activityId);
        data.put("range_statistics", flashRangeStats(storeId, activityId, from, to));
        return data;
    }

    private Map<String, Object> flashRangeStats(String storeId, String activityId,
                                                LocalDateTime from, LocalDateTime to) {
        StringBuilder where = new StringBuilder(" WHERE r.store_id = ? AND r.activity_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        args.add(activityId);
        if (from != null) {
            where.append(" AND r.created_at >= ?");
            args.add(Timestamp.valueOf(from));
        }
        if (to != null) {
            where.append(" AND r.created_at <= ?");
            args.add(Timestamp.valueOf(to));
        }
        Map<String, Object> stats = jdbcTemplate.queryForMap(
                "SELECT COUNT(*) AS grab_count, COALESCE(SUM(r.quantity), 0) AS grab_quantity, "
                        + "SUM(CASE WHEN r.status = 'PAID' THEN 1 ELSE 0 END) AS paid_count, "
                        + "COALESCE(SUM(CASE WHEN r.status = 'PAID' THEN r.quantity ELSE 0 END), 0) AS paid_quantity, "
                        + "SUM(CASE WHEN r.status = 'ORDER_CREATED' THEN 1 ELSE 0 END) AS order_created_count, "
                        + "SUM(CASE WHEN r.status = 'CANCELLED' THEN 1 ELSE 0 END) AS cancelled_count, "
                        + "SUM(CASE WHEN r.status = 'FAILED' THEN 1 ELSE 0 END) AS failed_count, "
                        + "SUM(CASE WHEN r.status = 'EXPIRED' THEN 1 ELSE 0 END) AS expired_count, "
                        + "COALESCE(SUM(CASE WHEN r.status = 'PAID' THEN r.quantity * i.sale_price_cents ELSE 0 END), 0) AS paid_gmv_cents "
                        + "FROM flash_sale_records r LEFT JOIN flash_sale_items i ON i.id = r.activity_item_id "
                        + where, args.toArray());
        List<Object> refundArgs = new ArrayList<>();
        refundArgs.add(storeId);
        refundArgs.add(activityId);
        StringBuilder refundWhere = new StringBuilder();
        if (from != null) {
            refundWhere.append(" AND COALESCE(rf.completed_at, rf.updated_at) >= ?");
            refundArgs.add(Timestamp.valueOf(from));
        }
        if (to != null) {
            refundWhere.append(" AND COALESCE(rf.completed_at, rf.updated_at) <= ?");
            refundArgs.add(Timestamp.valueOf(to));
        }
        Map<String, Object> refunds = jdbcTemplate.queryForMap(
                "SELECT COUNT(*) AS refund_count, COALESCE(SUM(rf.amount_cents), 0) AS refund_amount_cents "
                        + "FROM refunds rf JOIN orders o ON o.id = rf.order_id AND o.store_id = rf.store_id "
                        + "WHERE rf.store_id = ? AND rf.status = 'SUCCEEDED' AND EXISTS "
                        + "(SELECT 1 FROM order_items oi WHERE oi.order_id = o.id "
                        + "AND oi.activity_id = ?)" + refundWhere, refundArgs.toArray());
        Map<String, Object> range = new LinkedHashMap<>();
        range.put("from", from == null ? null : OpsSupport.instant(from));
        range.put("to", to == null ? null : OpsSupport.instant(to));
        range.put("filter_basis", "RECORD_CREATED_AT_REFUND_COMPLETED_AT");
        range.put("grab_count", numberOrZero(stats.get("grab_count")));
        range.put("grab_quantity", numberOrZero(stats.get("grab_quantity")));
        range.put("paid_count", numberOrZero(stats.get("paid_count")));
        range.put("paid_quantity", numberOrZero(stats.get("paid_quantity")));
        range.put("order_created_count", numberOrZero(stats.get("order_created_count")));
        range.put("cancelled_count", numberOrZero(stats.get("cancelled_count")));
        range.put("failed_count", numberOrZero(stats.get("failed_count")));
        range.put("expired_count", numberOrZero(stats.get("expired_count")));
        range.put("paid_gmv_cents", numberOrZero(stats.get("paid_gmv_cents")));
        range.put("gmv_cents", numberOrZero(stats.get("paid_gmv_cents")));
        range.put("refund_count", numberOrZero(refunds.get("refund_count")));
        range.put("refund_amount_cents", numberOrZero(refunds.get("refund_amount_cents")));
        return range;
    }

    // ------------------------------------------------------------------ direct writes

    private CouponCreateRequest couponRequest(JsonNode args) {
        String scopeType = optText(args, "scope_type");
        if (scopeType == null) {
            scopeType = "ALL_STORE_PRODUCTS";
        }
        return new CouponCreateRequest(
                text(args, "name"), text(args, "coupon_type"), optLong(args, "threshold_cents"),
                optLong(args, "discount_amount_cents"), optInt(args, "discount_rate_bps"),
                optLong(args, "max_discount_cents"), scopeType,
                stringList(args.get("scope_ids")), optInt(args, "total_quantity"),
                optInt(args, "per_user_limit"), text(args, "claim_start_at"),
                text(args, "claim_end_at"), text(args, "use_start_at"),
                text(args, "use_end_at"));
    }

    private FlashSaleCreateRequest flashSaleRequest(JsonNode args) {
        List<FlashSaleItemInput> items = new ArrayList<>();
        for (JsonNode item : args.get("items")) {
            items.add(new FlashSaleItemInput(item.get("sku_id").asText(),
                    item.get("sale_price_cents").asLong(),
                    item.get("activity_stock").asInt(), item.get("per_user_limit").asInt(),
                    item.has("allow_coupon") && item.get("allow_coupon").asBoolean()));
        }
        return new FlashSaleCreateRequest(text(args, "name"), text(args, "start_at"),
                text(args, "end_at"), items);
    }

    // ------------------------------------------------------------------ HITL proposals

    private ToolInvokeResult propose(ToolDefinition def, JsonNode args, String userId,
                                     String storeId, ToolInvokeRequest request) {
        String key = normalizeIdemKey(request.idempotencyKey());
        JsonNode params = actionParams(def.name(), args);
        String summary = proposalSummary(def, args);
        ActionProposalService.ProposalResult proposal = actionProposalService.propose(
                userId, storeId, key, new ActionProposalRequest(def.actionType(), def.hitlMode(),
                        params, summary, null), request.runId());
        ActionProposalResponse response = proposal.response();
        Map<String, Object> data = toMap(response);
        return ToolInvokeResult.waiting(response.approvalId(), "等待人工处理", data);
    }

    private String proposalSummary(ToolDefinition def, JsonNode args) {
        String text = "Agent 工具 " + def.name();
        return text.length() > 200 ? text.substring(0, 200) : text;
    }

    private JsonNode actionParams(String toolName, JsonNode args) {
        ObjectNode params = objectMapper.createObjectNode();
        switch (toolName) {
            case "contact_customer" -> {
                copyIfPresent(args, params, "order_id");
                copyIfPresent(args, params, "anomaly_id");
                params.put("channel", "IN_APP");
                copyIfPresent(args, params, "content");
            }
            case "create_product_draft" -> {
                copyIfPresent(args, params, "spu_code");
                copyIfPresent(args, params, "category_id");
                copyIfPresent(args, params, "title");
                params.put("brand", optText(args, "brand") == null ? "" : optText(args, "brand"));
                params.put("description", optText(args, "description") == null ? ""
                        : optText(args, "description"));
                copyIfPresent(args, params, "selling_points");
                copyIfPresent(args, params, "images");
                ArrayNode skus = params.putArray("skus");
                if (args.has("skus") && args.get("skus").isArray()) {
                    for (JsonNode sku : args.get("skus")) {
                        ObjectNode node = skus.addObject();
                        node.put("sku_code", sku.path("sku_code").asText());
                        node.set("spec", sku.has("spec") && sku.get("spec").isObject()
                                ? sku.get("spec").deepCopy() : objectMapper.createObjectNode());
                        node.put("price_cents", sku.path("price_cents").asLong());
                        node.put("cost_cents", sku.path("cost_cents").asLong());
                    }
                }
            }
            case "update_product_draft" -> {
                copyIfPresent(args, params, "product_id");
                copyIfPresent(args, params, "expected_version");
                ObjectNode content = objectMapper.createObjectNode();
                boolean anyContent = false;
                for (String field : List.of("title", "category_id", "brand", "description",
                        "selling_points", "images")) {
                    if (args.has(field)) {
                        content.set(field, args.get(field).deepCopy());
                        anyContent = true;
                    }
                }
                if (anyContent) {
                    params.set("content", content);
                }
                if (args.has("skus")) {
                    params.set("skus", args.get("skus").deepCopy());
                }
                List<String> changed = new ArrayList<>();
                for (String field : List.of("title", "category_id", "brand", "description",
                        "selling_points", "images", "skus")) {
                    if (args.has(field)) {
                        changed.add(field);
                    }
                }
                params.put("change_summary", changed.isEmpty() ? "更新商品草稿"
                        : "更新商品草稿字段：" + String.join(",", changed));
            }
            case "send_customer_reply" -> {
                copyIfPresent(args, params, "ticket_id");
                copyIfPresent(args, params, "message_id");
                String hash = optText(args, "content_hash");
                if (hash != null && hash.matches("^[a-f0-9]{64}$")) {
                    params.put("content_hash", hash);
                }
            }
            case "propose_product_price_change" -> {
                copyIfPresent(args, params, "product_id");
                copyIfPresent(args, params, "expected_version");
                ObjectNode prices = objectMapper.createObjectNode();
                for (JsonNode item : args.path("sku_prices")) {
                    prices.put(item.path("sku_id").asText(), item.path("new_price_cents").asLong());
                }
                params.set("sku_prices", prices);
            }
            case "propose_refund" -> {
                copyIfPresent(args, params, "order_id");
                copyIfPresent(args, params, "refund_type");
                copyIfPresent(args, params, "reason_code");
                ArrayNode items = params.putArray("items");
                for (JsonNode item : args.path("items")) {
                    ObjectNode node = items.addObject();
                    node.put("order_item_id", item.asText());
                }
            }
            case "propose_reship", "propose_compensation", "propose_inventory_adjustment",
                    "propose_coupon_publish", "propose_coupon_quantity_increase",
                    "propose_flash_sale_publish", "propose_flash_sale_stock_increase",
                    "propose_campaign_budget_change", "propose_campaign_pause",
                    "resume_ad_campaign", "propose_product_offline", "propose_product_publish",
                    "propose_product_rollback", "propose_purchase_order",
                    "pause_coupon", "resume_coupon", "end_coupon",
                    "pause_flash_sale", "resume_flash_sale", "end_flash_sale",
                    "expedite_warehouse", "mark_order_risk", "import_ads_csv" -> {
                ((ObjectNode) args).fields().forEachRemaining(entry -> {
                    if (!"run_id".equals(entry.getKey()) && !"step_id".equals(entry.getKey())
                            && !"call_id".equals(entry.getKey())
                            && !"idempotency_key".equals(entry.getKey())) {
                        params.set(entry.getKey(), entry.getValue().deepCopy());
                    }
                });
            }
            default -> throw new ApiException(ErrorCode.TOOL_NOT_FOUND, "工具未在本服务处理");
        }
        return params;
    }

    private void copyIfPresent(JsonNode from, ObjectNode to, String field) {
        if (from.has(field)) {
            to.set(field, from.get(field).deepCopy());
        }
    }

    // ------------------------------------------------------------------ helpers

    private ToolInvokeResult mapApiException(ToolDefinition def, ApiException ex) {
        String code = ex.getErrorCode().code();
        String message = safeMessage(ex.getMessage(), ex.getErrorCode().description());
        if (REJECTED_CODES.contains(code)) {
            return rejectedFor(def, code, message);
        }
        if ("TOOL_TIMEOUT".equals(code)) {
            return failedFor(def, "TOOL_TIMEOUT", message);
        }
        return failedFor(def, code, message);
    }

    private ToolInvokeResult rejectedFor(ToolDefinition def, String code, String message) {
        String safeCode = def.errorTypes().contains(code) ? code
                : (def.errorTypes().contains("FORBIDDEN") ? "FORBIDDEN" : "TOOL_FAILED");
        if ("TOOL_FAILED".equals(safeCode)) {
            return ToolInvokeResult.failed("TOOL_FAILED", message);
        }
        return ToolInvokeResult.rejected(safeCode, message);
    }

    private ToolInvokeResult failedFor(ToolDefinition def, String code, String message) {
        String safeCode = def.errorTypes().contains(code) ? code : "TOOL_FAILED";
        return ToolInvokeResult.failed(safeCode, message);
    }

    private ToolInvokeResult outputCompatible(ToolDefinition def, ToolInvokeResult result) {
        if (result == null) {
            return failedFor(def, "TOOL_FAILED", ErrorCode.TOOL_FAILED.description());
        }
        if (result.errorCode() != null && !def.errorTypes().contains(result.errorCode())) {
            if (REJECTED_CODES.contains(result.errorCode()) && def.errorTypes().contains("FORBIDDEN")) {
                return ToolInvokeResult.rejected("FORBIDDEN", result.message());
            }
            return ToolInvokeResult.failed("TOOL_FAILED", ErrorCode.TOOL_FAILED.description());
        }
        return result;
    }

    private ToolInvokeResult parseReplay(ToolDefinition def, String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            return failedFor(def, "TOOL_FAILED", "幂等响应缺失");
        }
        try {
            return objectMapper.readValue(bodyJson, ToolInvokeResult.class);
        } catch (Exception ex) {
            return failedFor(def, "TOOL_FAILED", "幂等响应解析失败");
        }
    }

    private void audit(DelegationPrincipal principal, ToolInvokeRequest request,
                       ToolDefinition def, ToolInvokeResult result, long durationMs,
                       boolean replayed, String action) {
        try {
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("tool_name", def.name());
            after.put("run_id", principal.runId());
            if (request.callId() != null) {
                after.put("call_id", OpsSupport.truncate(request.callId(), 128));
            }
            if (request.stepId() != null) {
                after.put("step_id", OpsSupport.truncate(request.stepId(), 128));
            }
            after.put("status", result.status());
            if (result.errorCode() != null) {
                after.put("error_code", result.errorCode());
            }
            if (result.approvalId() != null) {
                after.put("approval_id", result.approvalId());
            }
            after.put("duration_ms", durationMs);
            after.put("replayed", replayed);
            securityAuditService.recordStoreWithRun(principal.storeId(), "USER",
                    principal.userId(), SecurityAuditService.SOURCE_OPS_API, "TOOL_CALL",
                    UuidV7.nextString(), action, null, after, result.approvalId(),
                    principal.runId());
        } catch (RuntimeException ex) {
            log.warn("Failed to write tool audit: {}", ex.getClass().getSimpleName());
        }
    }

    private String requestHash(String toolName, JsonNode args, ToolInvokeRequest request) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("tool_name", toolName);
        canonical.put("args", objectMapper.convertValue(args, Object.class));
        canonical.put("run_id", request.runId());
        canonical.put("step_id", request.stepId());
        canonical.put("call_id", request.callId());
        canonical.put("idempotency_key", request.idempotencyKey());
        try {
            ObjectMapper sorted = objectMapper.copy();
            sorted.configure(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS,
                    true);
            return JsonCanonicalizer.sha256Hex(sorted.writeValueAsString(canonical));
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "工具幂等哈希计算失败");
        }
    }

    private String normalizeIdemKey(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) {
            trimmed = "missing-idempotency-key";
        }
        if (trimmed.length() >= 8 && trimmed.length() <= 128) {
            return trimmed;
        }
        return "sha256:" + JsonCanonicalizer.sha256Hex(trimmed);
    }

    private Map<String, Object> inventoryMap(InventoryRow row, Metrics metrics,
                                             List<String> alertTypes) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", row.id());
        item.put("store_id", row.storeId());
        item.put("sku_id", row.skuId());
        item.put("sku_code", row.skuCode());
        item.put("product_id", row.productId());
        item.put("product_title", row.productTitle());
        item.put("spec_json", snapshotSupport.readObject(row.specJson()));
        item.put("on_hand", row.onHand());
        item.put("reserved", row.reserved());
        item.put("locked", row.locked());
        item.put("available", metrics.available());
        item.put("version", row.version());
        item.put("safety_stock", metrics.safetyStock());
        item.put("lead_time_days", metrics.leadTimeDays());
        item.put("safety_cover_days", metrics.safetyCoverDays());
        item.put("paid_qty_7d", metrics.paidQty7d());
        item.put("refunded_qty_7d", metrics.refundedQty7d());
        item.put("net_sales_qty_7d", metrics.netSalesQty7d());
        item.put("avg_daily_net_sales_7d", metrics.avgDailyNetSales7d());
        item.put("net_sales_30d", metrics.netSales30d());
        item.put("on_order_qty", metrics.onOrderQty());
        item.put("target_stock", metrics.targetStock());
        item.put("suggested_qty", metrics.suggestedQty());
        item.put("sellable_days", metrics.sellableDays());
        item.put("inconsistent", metrics.inconsistent());
        item.put("threshold_version", metrics.thresholdVersion());
        item.put("alert_types", alertTypes);
        item.put("calculated_at", OpsSupport.instant(LocalDateTime.now(ZoneOffset.UTC)));
        return item;
    }

    private Map<String, Object> overrideMap(JsonNode args) {
        Map<String, Object> overrides = new LinkedHashMap<>();
        overrides.put("safety_stock", optInt(args, "safety_stock"));
        overrides.put("lead_time_days", optInt(args, "lead_time_days"));
        overrides.put("safety_cover_days", optInt(args, "safety_cover_days"));
        return overrides;
    }

    private JsonNode readJsonObject(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null && node.isObject() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private Map<String, Object> toMap(Object value) {
        if (value == null) {
            return new LinkedHashMap<>();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return result;
        }
        return objectMapper.convertValue(value, new TypeReference<Map<String, Object>>() {});
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private static String optText(JsonNode node, String field) {
        String value = text(node, field);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static Integer optInt(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isIntegralNumber() && value.canConvertToInt()
                ? value.asInt() : null;
    }

    private static Long optLong(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isIntegralNumber() ? value.asLong() : null;
    }

    private static List<String> stringList(JsonNode array) {
        if (array == null || array.isNull() || !array.isArray()) {
            return null;
        }
        List<String> values = new ArrayList<>();
        for (JsonNode item : array) {
            values.add(item.asText());
        }
        return values;
    }

    private static String joinStringArray(JsonNode array) {
        if (array == null || !array.isArray() || array.isEmpty()) {
            return null;
        }
        List<String> values = new ArrayList<>();
        for (JsonNode item : array) {
            values.add(item.asText());
        }
        return String.join(",", values);
    }

    private static long numberOrZero(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static String instant(Timestamp ts) {
        return ts == null ? null : OpsSupport.instant(ts.toLocalDateTime());
    }

    private static boolean isUuid(String value) {
        return value != null && OpsSupport.isUuid(value);
    }

    private static long durationMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    private static String safeMessage(String message, String fallback) {
        String safe = message == null || message.isBlank() ? fallback : message;
        safe = safe.replaceAll("[\\r\\n\\t]+", " ").trim();
        return safe.length() > 512 ? safe.substring(0, 512) : safe;
    }
}
