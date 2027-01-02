package com.shopops.inventory.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.catalog.repository.CatalogRows.OpsSkuRow;
import com.shopops.catalog.repository.OpsProductRepository;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.inventory.dto.InventoryPolicyResponse;
import com.shopops.inventory.dto.InventoryPolicyUpdateRequest;
import com.shopops.inventory.dto.InventoryResponse;
import com.shopops.inventory.repository.InventoryAlertRepository;
import com.shopops.inventory.repository.InventoryPolicyRepository;
import com.shopops.inventory.repository.InventoryRepository;
import com.shopops.inventory.repository.InventoryRows.InventoryRow;
import com.shopops.inventory.repository.InventoryRows.PolicyRow;
import com.shopops.inventory.service.InventoryMetricsService.Metrics;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** T14 inventory detail/list projections and SKU policy management. */
@Service
public class InventoryService {
    private static final String SOURCE_OPS_API = InventorySupport.SOURCE_OPS_API;

    private final InventoryRepository inventoryRepository;
    private final InventoryPolicyRepository policyRepository;
    private final InventoryAlertService alertService;
    private final InventoryMetricsService metricsService;
    private final InventorySupport support;
    private final OpsProductRepository productRepository;
    private final SecurityAuditService securityAuditService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public InventoryService(InventoryRepository inventoryRepository,
                            InventoryPolicyRepository policyRepository,
                            InventoryAlertService alertService,
                            InventoryMetricsService metricsService,
                            InventorySupport support,
                            OpsProductRepository productRepository,
                            SecurityAuditService securityAuditService,
                            ObjectMapper objectMapper,
                            PlatformTransactionManager transactionManager) {
        this.inventoryRepository = inventoryRepository;
        this.policyRepository = policyRepository;
        this.alertService = alertService;
        this.metricsService = metricsService;
        this.support = support;
        this.productRepository = productRepository;
        this.securityAuditService = securityAuditService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public PageResult<InventoryResponse> listInventory(String userId, String storeId, String skuId,
                                                       String alertType, Integer page,
                                                       Integer pageSize, String sort) {
        support.requireRead(userId, storeId);
        String normalizedSku = InventorySupport.optionalUuid(skuId, "sku_id");
        InventorySupport.requireEnum(alertType, "status", InventorySupport.ALERT_TYPES, true);
        String alertTypeValue = alertType == null || alertType.isBlank() ? null : alertType.trim();
        PageQuery query = InventorySupport.validatePage(page, pageSize);
        String sortValue = InventorySupport.validateInventorySort(sort);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (normalizedSku != null) {
            alertService.refreshSku(storeId, normalizedSku, now);
        } else {
            alertService.refreshStore(storeId, now);
        }
        long total = inventoryRepository.countInventory(storeId, normalizedSku, alertTypeValue);
        List<InventoryRow> rows = inventoryRepository.listInventory(storeId, normalizedSku,
                alertTypeValue, sortValue, query.pageSize(), query.offset());
        Map<String, List<String>> activeTypes = alertService.activeAlertTypes(storeId);
        List<InventoryResponse> items = rows.stream()
                .map(row -> toResponse(row, now, activeTypes.getOrDefault(row.skuId(), List.of())))
                .toList();
        return PageResult.of(items, total, query);
    }

    public InventoryResponse getInventory(String userId, String storeId, String skuId) {
        support.requireRead(userId, storeId);
        InventorySupport.requireUuidPath(skuId, "库存不存在");
        InventoryRow snapshot = inventoryRepository.findAnyBySku(skuId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "库存不存在"));
        if (!storeId.equals(snapshot.storeId())) {
            support.crossStore(userId, snapshot.storeId(), "inventory_belongs_to_other_store",
                    "/api/ops/inventory/" + skuId);
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        alertService.refreshSku(storeId, skuId, now);
        InventoryRow row = inventoryRepository.findBySku(storeId, skuId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "库存不存在"));
        Map<String, List<String>> activeTypes = alertService.activeAlertTypes(storeId);
        return toResponse(row, now, activeTypes.getOrDefault(row.skuId(), List.of()));
    }

    public PageResult<InventoryPolicyResponse> listPolicies(String userId, String storeId,
                                                            String skuId, Integer page,
                                                            Integer pageSize) {
        support.requireRead(userId, storeId);
        String normalizedSku = InventorySupport.optionalUuid(skuId, "sku_id");
        PageQuery query = InventorySupport.validatePage(page, pageSize);
        long total = policyRepository.count(storeId, normalizedSku);
        List<InventoryPolicyResponse> items = policyRepository
                .list(storeId, normalizedSku, query.pageSize(), query.offset()).stream()
                .map(InventoryService::toPolicyResponse)
                .toList();
        return PageResult.of(items, total, query);
    }

    public InventoryPolicyResponse updatePolicy(String userId, String storeId, String skuId,
                                                InventoryPolicyUpdateRequest request) {
        support.requireWriteRole(userId, storeId);
        InventorySupport.requireUuidPath(skuId, "SKU 不存在");
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        int safetyStock = requireNonNegative(request.safetyStock(), "safety_stock");
        int leadTimeDays = requireNonNegative(request.leadTimeDays(), "lead_time_days");
        int safetyCoverDays = requireNonNegative(request.safetyCoverDays(), "safety_cover_days");
        int nearStockoutDays = requireNonNegative(request.nearStockoutDays(), "near_stockout_days");
        int slowMovingDays = requireNonNegative(request.slowMovingDays(), "slow_moving_days");
        int slowMovingMin = requireNonNegative(request.slowMovingMinAvailable(),
                "slow_moving_min_available");
        Long expectedVersion = request.expectedVersion();
        if (expectedVersion != null && expectedVersion < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "expected_version 不能为负",
                    Map.of("field", "expected_version"));
        }
        OpsSkuRow sku = productRepository.findSkuById(skuId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "SKU 不存在"));
        if (!storeId.equals(sku.storeId())) {
            support.crossStore(userId, sku.storeId(), "sku_belongs_to_other_store",
                    "/api/ops/inventory/policies/" + skuId);
        }
        if (sku.deletedAt() != null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "SKU 不存在");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        PolicyRow saved = transactionTemplate.execute(tx -> {
            PolicyRow existing = policyRepository.findByStoreSkuForUpdate(storeId, skuId)
                    .orElse(null);
            if (existing == null) {
                if (expectedVersion != null && expectedVersion != 0L) {
                    throw versionConflict(expectedVersion, 0L);
                }
                String id = UuidV7.nextString();
                policyRepository.insert(id, storeId, skuId, safetyStock, leadTimeDays,
                        safetyCoverDays, nearStockoutDays, slowMovingDays, slowMovingMin, now);
                Map<String, Object> after = policyMap(id, storeId, skuId, safetyStock, leadTimeDays,
                        safetyCoverDays, nearStockoutDays, slowMovingDays, slowMovingMin, 0L);
                after.put("inventory_changed", false);
                securityAuditService.recordStore(storeId, "USER", userId, SOURCE_OPS_API,
                        "INVENTORY_POLICY", id, "INVENTORY_POLICY_UPDATED", null, after);
            } else {
                if (expectedVersion != null && expectedVersion != existing.version()) {
                    throw versionConflict(expectedVersion, existing.version());
                }
                int updated = policyRepository.update(existing.id(), existing.version(),
                        safetyStock, leadTimeDays, safetyCoverDays, nearStockoutDays,
                        slowMovingDays, slowMovingMin, now);
                if (updated != 1) {
                    throw versionConflict(expectedVersion == null ? existing.version()
                            : expectedVersion, existing.version());
                }
                Map<String, Object> before = policyMap(existing.id(), storeId, skuId,
                        existing.safetyStock(), existing.leadTimeDays(), existing.safetyCoverDays(),
                        existing.nearStockoutDays(), existing.slowMovingDays(),
                        existing.slowMovingMinAvailable(), existing.version());
                Map<String, Object> after = policyMap(existing.id(), storeId, skuId, safetyStock,
                        leadTimeDays, safetyCoverDays, nearStockoutDays, slowMovingDays,
                        slowMovingMin, existing.version() + 1);
                after.put("inventory_changed", false);
                securityAuditService.recordStore(storeId, "USER", userId, SOURCE_OPS_API,
                        "INVENTORY_POLICY", existing.id(), "INVENTORY_POLICY_UPDATED", before,
                        after);
            }
            alertService.refreshSku(storeId, skuId, now);
            return policyRepository.findByStoreSku(storeId, skuId).orElseThrow(() ->
                    new ApiException(ErrorCode.INTERNAL_ERROR, "库存策略保存失败"));
        });
        return toPolicyResponse(saved);
    }

    private InventoryResponse toResponse(InventoryRow row, LocalDateTime now,
                                         List<String> alertTypes) {
        Metrics metrics = metricsService.compute(row.storeId(), row, now);
        long available = row.onHand() - row.reserved() - row.locked();
        return new InventoryResponse(
                row.id(),
                row.storeId(),
                row.skuId(),
                row.onHand(),
                row.reserved(),
                row.locked(),
                available,
                row.version(),
                row.updatedAt(),
                row.skuCode(),
                row.productId(),
                row.productTitle(),
                parseSpec(row.specJson()),
                metrics.suggestedQty(),
                metrics.sellableDays(),
                metrics.paidQty7d(),
                metrics.netSalesQty7d(),
                metrics.avgDailyNetSales7d(),
                metrics.onOrderQty(),
                metrics.targetStock(),
                alertTypes);
    }

    private JsonNode parseSpec(String specJson) {
        if (specJson == null || specJson.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(specJson);
            return node != null && node.isObject() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private static InventoryPolicyResponse toPolicyResponse(PolicyRow row) {
        return new InventoryPolicyResponse(row.id(), row.storeId(), row.skuId(), row.safetyStock(),
                row.leadTimeDays(), row.safetyCoverDays(), row.nearStockoutDays(),
                row.slowMovingDays(), row.slowMovingMinAvailable(), row.version());
    }

    private static Map<String, Object> policyMap(String id, String storeId, String skuId,
                                                 int safetyStock, int leadTimeDays,
                                                 int safetyCoverDays, int nearStockoutDays,
                                                 int slowMovingDays, int slowMovingMin,
                                                 long version) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("policy_id", id);
        map.put("store_id", storeId);
        map.put("sku_id", skuId);
        map.put("safety_stock", safetyStock);
        map.put("lead_time_days", leadTimeDays);
        map.put("safety_cover_days", safetyCoverDays);
        map.put("near_stockout_days", nearStockoutDays);
        map.put("slow_moving_days", slowMovingDays);
        map.put("slow_moving_min_available", slowMovingMin);
        map.put("version", version);
        return map;
    }

    private static int requireNonNegative(Integer value, String field) {
        if (value == null || value < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 必须为非负整数",
                    Map.of("field", field));
        }
        return value;
    }

    private static ApiException versionConflict(long expected, long current) {
        return new ApiException(ErrorCode.VERSION_CONFLICT, "库存策略版本不一致",
                Map.of("expected_version", expected, "current_version", current));
    }
}
