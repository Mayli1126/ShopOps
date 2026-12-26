package com.shopops.inventory.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.approval.service.ApprovalSanitizer;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.inventory.dto.InventoryAlertCloseRequest;
import com.shopops.inventory.dto.InventoryAlertResponse;
import com.shopops.inventory.repository.InventoryAlertRepository;
import com.shopops.inventory.repository.InventoryRepository;
import com.shopops.inventory.repository.InventoryRows.AlertRow;
import com.shopops.inventory.repository.InventoryRows.InventoryRow;
import com.shopops.inventory.service.InventoryMetricsService.AlertSpec;
import com.shopops.inventory.service.InventoryMetricsService.Metrics;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** D25 deterministic inventory alert refresh, acknowledgement and closing. */
@Service
public class InventoryAlertService {
    private static final String INCONSISTENT = "INVENTORY_INCONSISTENT";
    private static final String AUTO_CLOSE_REASON = "AUTO_CLOSED";

    private final InventoryAlertRepository alertRepository;
    private final InventoryRepository inventoryRepository;
    private final InventoryMetricsService metricsService;
    private final InventorySupport support;
    private final ObjectMapper objectMapper;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final ApprovalSanitizer sanitizer;
    private final TransactionTemplate transactionTemplate;

    public InventoryAlertService(InventoryAlertRepository alertRepository,
                                 InventoryRepository inventoryRepository,
                                 InventoryMetricsService metricsService,
                                 InventorySupport support,
                                 ObjectMapper objectMapper,
                                 SecurityAuditService securityAuditService,
                                 OutboxEventService outboxEventService,
                                 ApprovalSanitizer sanitizer,
                                 PlatformTransactionManager transactionManager) {
        this.alertRepository = alertRepository;
        this.inventoryRepository = inventoryRepository;
        this.metricsService = metricsService;
        this.support = support;
        this.objectMapper = objectMapper;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.sanitizer = sanitizer;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /** Joins an existing caller transaction (receipt/adjust/policy) or opens one. */
    public void refreshSku(String storeId, String skuId, LocalDateTime now) {
        transactionTemplate.executeWithoutResult(tx -> refreshSkuInternal(storeId, skuId, now));
    }

    /** Refreshes every inventory row of a store, one SKU transaction at a time to bound locks. */
    public void refreshStore(String storeId, LocalDateTime now) {
        List<InventoryRow> rows = inventoryRepository.listAllInventory(storeId);
        for (InventoryRow row : rows) {
            refreshSku(storeId, row.skuId(), now);
        }
    }

    private void refreshSkuInternal(String storeId, String skuId, LocalDateTime now) {
        InventoryRow locked = inventoryRepository.findBySkuForUpdate(storeId, skuId).orElse(null);
        if (locked == null) {
            return;
        }
        Metrics metrics = metricsService.compute(storeId, locked, now);
        List<AlertSpec> desired = metricsService.evaluateAlerts(metrics);
        List<AlertRow> active = alertRepository.listActiveBySku(storeId, skuId);
        Map<String, AlertRow> activeByType = new LinkedHashMap<>();
        for (AlertRow row : active) {
            activeByType.put(row.alertType(), row);
        }
        Map<String, AlertSpec> desiredByType = new LinkedHashMap<>();
        for (AlertSpec spec : desired) {
            desiredByType.put(spec.alertType(), spec);
        }
        for (AlertRow existing : active) {
            AlertSpec spec = desiredByType.get(existing.alertType());
            if (spec != null) {
                String evidenceJson = metricsService.toJson(metricsService.evidenceFor(spec, metrics));
                alertRepository.updateEvidence(existing.id(), spec.severity(), evidenceJson, now);
            } else if (!INCONSISTENT.equals(existing.alertType())) {
                int closed = alertRepository.close(existing.id(), AUTO_CLOSE_REASON, now);
                if (closed == 1) {
                    emitClosed(storeId, existing, existing.status(), AUTO_CLOSE_REASON,
                            "SYSTEM", null, InventorySupport.SOURCE_INVENTORY_REFRESH, now);
                }
            }
        }
        for (AlertSpec spec : desired) {
            if (activeByType.containsKey(spec.alertType())) {
                continue;
            }
            String evidenceJson = metricsService.toJson(metricsService.evidenceFor(spec, metrics));
            String alertId = UuidV7.nextString();
            String activeKey = activeKey(storeId, skuId, spec.alertType());
            AlertRow row = new AlertRow(alertId, storeId, skuId, spec.alertType(), "OPEN",
                    spec.severity(), evidenceJson, activeKey, now, null, null, null, now, now);
            alertRepository.insert(row);
            emitOpened(row, now);
        }
    }

    private void emitOpened(AlertRow alert, LocalDateTime now) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("alert_id", alert.id());
        after.put("sku_id", alert.skuId());
        after.put("alert_type", alert.alertType());
        after.put("status", "OPEN");
        after.put("severity", alert.severity());
        securityAuditService.recordStore(alert.storeId(), "SYSTEM", null,
                InventorySupport.SOURCE_INVENTORY_REFRESH, "INVENTORY_ALERT", alert.id(),
                "INVENTORY_ALERT_OPENED", null, after);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("alert_id", alert.id());
        payload.put("sku_id", alert.skuId());
        payload.put("alert_type", alert.alertType());
        payload.put("severity", alert.severity());
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "inventory.alert.opened", alert.storeId(), "INVENTORY_ALERT", alert.id(), 1L,
                payload, null));
    }

    private void emitClosed(String storeId, AlertRow alert, String beforeStatus, String reason,
                            String actorType, String actorId, String source, LocalDateTime now) {
        String safeReason = sanitizer.sanitizeText(reason, 255);
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", beforeStatus);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("alert_id", alert.id());
        after.put("sku_id", alert.skuId());
        after.put("alert_type", alert.alertType());
        after.put("status", "CLOSED");
        after.put("close_reason", safeReason);
        securityAuditService.recordStore(storeId, actorType, actorId, source, "INVENTORY_ALERT",
                alert.id(), "INVENTORY_ALERT_CLOSED", before, after);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("alert_id", alert.id());
        payload.put("sku_id", alert.skuId());
        payload.put("alert_type", alert.alertType());
        payload.put("close_reason", safeReason);
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "inventory.alert.closed", storeId, "INVENTORY_ALERT", alert.id(), 2L, payload,
                null));
    }

    public PageResult<InventoryAlertResponse> listAlerts(String userId, String storeId,
                                                         String status, String alertType,
                                                         String skuId, Integer page,
                                                         Integer pageSize, String sort) {
        support.requireRead(userId, storeId);
        InventorySupport.requireEnum(status, "status", InventorySupport.ALERT_STATUSES, true);
        InventorySupport.requireEnum(alertType, "alert_type", InventorySupport.ALERT_TYPES, true);
        String normalizedSku = InventorySupport.optionalUuid(skuId, "sku_id");
        PageQuery query = InventorySupport.validatePage(page, pageSize);
        String sortValue = InventorySupport.validateSort(sort);
        String statusValue = status == null || status.isBlank() ? null : status.trim();
        String alertTypeValue = alertType == null || alertType.isBlank() ? null : alertType.trim();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (normalizedSku != null) {
            refreshSku(storeId, normalizedSku, now);
        } else {
            refreshStore(storeId, now);
        }
        long total = alertRepository.count(storeId, statusValue, alertTypeValue, normalizedSku);
        List<InventoryAlertResponse> items = alertRepository
                .list(storeId, statusValue, alertTypeValue, normalizedSku, sortValue,
                        query.pageSize(), query.offset()).stream()
                .map(this::toResponse)
                .toList();
        return PageResult.of(items, total, query);
    }

    public InventoryAlertResponse acknowledge(String userId, String storeId, String alertId) {
        support.requireWriteRole(userId, storeId);
        InventorySupport.requireUuidPath(alertId, "库存预警不存在");
        AlertRow snapshot = alertRepository.findById(alertId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "库存预警不存在"));
        if (!storeId.equals(snapshot.storeId())) {
            support.crossStore(userId, snapshot.storeId(), "alert_belongs_to_other_store",
                    "/api/ops/inventory/alerts/" + alertId + "/ack");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        return transactionTemplate.execute(tx -> {
            AlertRow locked = alertRepository.findByIdForUpdate(alertId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "库存预警不存在"));
            if (!storeId.equals(locked.storeId())) {
                support.crossStore(userId, locked.storeId(), "alert_belongs_to_other_store",
                        "/api/ops/inventory/alerts/" + alertId + "/ack");
            }
            if ("ACKNOWLEDGED".equals(locked.status())) {
                return toResponse(locked);
            }
            if (!"OPEN".equals(locked.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "当前预警状态不可确认",
                        Map.of("status", locked.status()));
            }
            int updated = alertRepository.acknowledge(locked.id(), now);
            if (updated != 1) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "预警状态并发冲突");
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", "OPEN");
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("alert_id", locked.id());
            after.put("sku_id", locked.skuId());
            after.put("alert_type", locked.alertType());
            after.put("status", "ACKNOWLEDGED");
            securityAuditService.recordStore(storeId, "USER", userId,
                    InventorySupport.SOURCE_OPS_API, "INVENTORY_ALERT", locked.id(),
                    "INVENTORY_ALERT_ACKNOWLEDGED", before, after);
            return toResponse(alertRepository.findById(locked.id()).orElse(locked));
        });
    }

    public InventoryAlertResponse close(String userId, String storeId, String alertId,
                                        InventoryAlertCloseRequest request) {
        support.requireWriteRole(userId, storeId);
        InventorySupport.requireUuidPath(alertId, "库存预警不存在");
        String reason = request == null || request.reason() == null ? null : request.reason().trim();
        if (reason == null || reason.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "reason 不能为空",
                    Map.of("field", "reason"));
        }
        if (reason.length() > 255) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "reason 长度不能超过 255",
                    Map.of("field", "reason"));
        }
        AlertRow snapshot = alertRepository.findById(alertId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "库存预警不存在"));
        if (!storeId.equals(snapshot.storeId())) {
            support.crossStore(userId, snapshot.storeId(), "alert_belongs_to_other_store",
                    "/api/ops/inventory/alerts/" + alertId + "/close");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        return transactionTemplate.execute(tx -> {
            AlertRow locked = alertRepository.findByIdForUpdate(alertId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "库存预警不存在"));
            if (!storeId.equals(locked.storeId())) {
                support.crossStore(userId, locked.storeId(), "alert_belongs_to_other_store",
                        "/api/ops/inventory/alerts/" + alertId + "/close");
            }
            if ("CLOSED".equals(locked.status())) {
                return toResponse(locked);
            }
            if (!"OPEN".equals(locked.status()) && !"ACKNOWLEDGED".equals(locked.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "当前预警状态不可关闭",
                        Map.of("status", locked.status()));
            }
            int updated = alertRepository.close(locked.id(), reason, now);
            if (updated != 1) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "预警状态并发冲突");
            }
            emitClosed(storeId, locked, locked.status(), reason, "USER", userId,
                    InventorySupport.SOURCE_OPS_API, now);
            return toResponse(alertRepository.findById(locked.id()).orElse(locked));
        });
    }

    public InventoryAlertResponse toResponse(AlertRow row) {
        JsonNode evidence = metricsService.readJson(row.evidenceJson());
        if (evidence == null || !evidence.isObject()) {
            evidence = objectMapper.createObjectNode();
        }
        return new InventoryAlertResponse(row.id(), row.storeId(), row.skuId(), row.alertType(),
                row.status(), row.severity(), evidence, row.activeKey(), row.openedAt(),
                row.closedAt(), row.closeReason(), row.acknowledgedAt());
    }

    public Map<String, List<String>> activeAlertTypes(String storeId) {
        Map<String, List<String>> types = new LinkedHashMap<>();
        for (AlertRow row : alertRepository.listActiveByStore(storeId)) {
            types.computeIfAbsent(row.skuId(), ignored -> new ArrayList<>()).add(row.alertType());
        }
        for (List<String> list : types.values()) {
            list.sort((a, b) -> {
                int ia = InventorySupport.ALERT_TYPE_ORDER.indexOf(a);
                int ib = InventorySupport.ALERT_TYPE_ORDER.indexOf(b);
                return Integer.compare(ia, ib);
            });
        }
        return types;
    }

    public static String activeKey(String storeId, String skuId, String alertType) {
        return storeId + ":" + skuId + ":" + alertType;
    }
}
