package com.shopops.simulator.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.config.AuthProperties;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.support.OpsSupport;
import com.shopops.simulator.dto.ResetBatchResponse;
import com.shopops.simulator.dto.SimulatorAgentResultRequest;
import com.shopops.simulator.dto.SimulatorResetRequest;
import com.shopops.simulator.repository.ResetBatchRepository;
import com.shopops.simulator.repository.ResetBatchRepository.ResetBatchRow;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** T19 two-phase demo reset (ADR 0014/D27): Phase A shopops only, reset_batches state owned here. */
@Service
public class SimulatorResetService {
    private static final Set<String> RESET_ENVS = Set.of("dev", "test", "demo");
    private static final Set<String> INJECT_ENVS = Set.of("dev", "test", "demo", "eval");
    private static final String SOURCE = "SIMULATOR";
    private static final List<String> CLEAR_TABLES = List.of(
            "coupon_usages", "user_coupons", "coupons", "flash_sale_records", "flash_sale_items",
            "flash_sale_activities", "reshipment_items", "reshipments", "return_orders",
            "refund_items", "product_reviews", "logistics_events", "logistics", "refunds",
            "payments", "anomaly_actions", "anomaly_tickets", "notifications", "support_messages",
            "support_tickets", "ad_import_errors", "ad_import_batches", "ad_metrics_daily",
            "ad_anomaly_findings", "ad_campaigns", "approval_events", "approval_requests",
            "purchase_order_receipts", "purchase_orders", "inventory_alerts", "inventory_policies",
            "inventory_logs", "inventory", "product_compliance_checks", "product_versions",
            "product_skus", "products", "order_items", "orders", "cart_items", "carts",
            "outbox_events", "store_configs", "idempotency_records", "audit_logs");

    private final AuthProperties authProperties;
    private final boolean simulatorEnabled;
    private final String serviceToken;
    private final ResetBatchRepository batchRepository;
    private final DemoSeedGenerator seedGenerator;
    private final SecurityAuditService securityAuditService;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public SimulatorResetService(AuthProperties authProperties,
                                 @Value("${shopops.simulator.enabled:true}") boolean simulatorEnabled,
                                 @Value("${shopops.service-token:}") String serviceToken,
                                 ResetBatchRepository batchRepository,
                                 DemoSeedGenerator seedGenerator,
                                 SecurityAuditService securityAuditService,
                                 JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                 PlatformTransactionManager transactionManager) {
        this.authProperties = authProperties;
        this.simulatorEnabled = simulatorEnabled;
        this.serviceToken = serviceToken;
        this.batchRepository = batchRepository;
        this.seedGenerator = seedGenerator;
        this.securityAuditService = securityAuditService;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public static void requireEnv(AuthProperties authProperties, Set<String> allowed,
                                  String message) {
        String env = authProperties.getEnvironment() == null ? ""
                : authProperties.getEnvironment().trim().toLowerCase();
        if (!allowed.contains(env)) {
            throw new ApiException(ErrorCode.FORBIDDEN, message,
                    Map.of("environment", env));
        }
    }

    public ResetBatchResponse reset(String userId, SimulatorResetRequest request) {
        requirePlatformAdmin(userId);
        if (!simulatorEnabled) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "模拟器未启用");
        }
        requireEnv(authProperties, RESET_ENVS, "仅 dev/test/demo 环境允许重置演示数据");
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        String batchId = request.batchId() == null ? "" : request.batchId().trim();
        if (batchId.isEmpty() || batchId.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "batch_id 长度须为 1-128",
                    Map.of("field", "batch_id"));
        }
        if (!"DEMO".equals(request.scope())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "scope 仅支持 DEMO",
                    Map.of("field", "scope"));
        }
        List<String> requestedStoreIds = request.storeIds();
        List<DemoSeedGenerator.StoreTarget> targets = resolveTargets(requestedStoreIds);
        List<String> targetIds = targets.stream().map(DemoSeedGenerator.StoreTarget::storeId)
                .toList();
        ResetBatchRow existing = batchRepository.findByBatchId(batchId).orElse(null);
        if (existing != null) {
            if (!"DEMO".equals(existing.scope())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "batch_id 已用于其他重置请求");
            }
            List<String> existingIds = parseStoreIds(existing.storeIdsJson());
            if (requestedStoreIds != null && !new LinkedHashSet<>(existingIds)
                    .equals(new LinkedHashSet<>(targetIds))) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "batch_id 已用于其他店铺集合");
            }
            return toResponse(existing);
        }
        LocalDateTime started = LocalDateTime.now(ZoneOffset.UTC);
        String batchRowId = UuidV7.nextString();
        String storeIdsJson = toJson(targetIds);
        ResetBatchRow row = new ResetBatchRow(batchRowId, batchId, "DEMO", storeIdsJson, "STARTED",
                userId, started, null, null, null, null, started, started);
        try {
            batchRepository.insert(row);
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            ResetBatchRow raced = batchRepository.findByBatchId(batchId).orElseThrow(() ->
                    new ApiException(ErrorCode.STATE_CONFLICT, "batch_id 并发冲突"));
            return toResponse(raced);
        }
        try {
            ResetBatchRow completed = transactionTemplate.execute(tx -> {
                LocalDateTime phaseStart = LocalDateTime.now(ZoneOffset.UTC);
                for (String storeId : targetIds) {
                    clearStoreData(storeId);
                }
                Map<String, Object> seedSummary = seedGenerator.seed(targets);
                LocalDateTime finished = LocalDateTime.now(ZoneOffset.UTC);
                int updated = batchRepository.updatePhaseAFinished(batchRowId, "AGENT_PENDING",
                        finished, finished);
                if (updated != 1) {
                    throw new ApiException(ErrorCode.STATE_CONFLICT, "重置批次状态并发冲突");
                }
                Map<String, Object> auditAfter = new LinkedHashMap<>();
                auditAfter.put("batch_id", batchId);
                auditAfter.put("scope", "DEMO");
                auditAfter.put("status", "AGENT_PENDING");
                auditAfter.put("store_ids", targetIds);
                auditAfter.put("phase_a_started_at", OpsSupport.instant(phaseStart));
                auditAfter.put("phase_a_finished_at", OpsSupport.instant(finished));
                auditAfter.put("seed", seedSummary);
                for (String storeId : targetIds) {
                    securityAuditService.recordStore(storeId, "USER", userId, SOURCE,
                            "RESET_BATCH", batchRowId, "SIMULATOR_RESET_PHASE_A", null,
                            auditAfter);
                }
                if (targetIds.isEmpty()) {
                    securityAuditService.recordGlobal("SIMULATOR_RESET_PHASE_A", "USER", userId,
                            "RESET_BATCH", batchRowId, null, auditAfter);
                }
                return batchRepository.findByBatchId(batchId).orElseThrow(() ->
                        new ApiException(ErrorCode.INTERNAL_ERROR, "重置批次读取失败"));
            });
            return toResponse(completed);
        } catch (RuntimeException ex) {
            LocalDateTime failedAt = LocalDateTime.now(ZoneOffset.UTC);
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("phase", "A");
            error.put("error", ex instanceof ApiException api ? api.getErrorCode().code()
                    : "PHASE_A_FAILED");
            try {
                batchRepository.updatePhaseAFailed(batchRowId, failedAt, toJson(error), failedAt);
                Map<String, Object> auditAfter = new LinkedHashMap<>();
                auditAfter.put("batch_id", batchId);
                auditAfter.put("status", "FAILED");
                auditAfter.put("phase", "A");
                auditAfter.put("error", error.get("error"));
                for (String storeId : targetIds) {
                    securityAuditService.recordStoreIndependent(storeId, "USER", userId, SOURCE,
                            "RESET_BATCH", batchRowId, "SIMULATOR_RESET_FAILED", null, auditAfter);
                }
            } catch (RuntimeException ignored) {
                // best effort FAILED marker
            }
            if (ex instanceof ApiException api) {
                throw api;
            }
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "演示数据重置阶段 A 失败");
        }
    }

    public ResetBatchResponse agentResult(String userId, String batchIdRaw, String tokenHeader,
                                          SimulatorAgentResultRequest request) {
        requirePlatformAdmin(userId);
        if (!simulatorEnabled) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "模拟器未启用");
        }
        if (serviceToken == null || serviceToken.isBlank() || tokenHeader == null
                || !MessageDigest.isEqual(tokenHeader.getBytes(StandardCharsets.UTF_8),
                serviceToken.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "服务凭证无效");
        }
        String batchId = batchIdRaw == null ? "" : batchIdRaw.trim();
        if (batchId.isEmpty() || batchId.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "batch_id 不合法",
                    Map.of("field", "batchId"));
        }
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        if (!"AGENT".equals(request.phase())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "phase 仅支持 AGENT",
                    Map.of("field", "phase"));
        }
        if (!"SUCCESS".equals(request.result()) && !"FAILED".equals(request.result())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "result 仅支持 SUCCESS/FAILED",
                    Map.of("field", "result"));
        }
        String errorSummary = request.errorSummary() == null ? null
                : OpsSupport.truncate(request.errorSummary().trim(), 512);
        if (errorSummary != null && errorSummary.isEmpty()) {
            errorSummary = null;
        }
        String finalErrorSummary = errorSummary;
        return transactionTemplate.execute(tx -> {
            ResetBatchRow batch = batchRepository.findByBatchIdForUpdate(batchId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "重置批次不存在"));
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            if ("COMPLETED".equals(batch.status())) {
                if ("SUCCESS".equals(request.result())) {
                    return toResponse(batch);
                }
                throw new ApiException(ErrorCode.STATE_CONFLICT, "重置批次已完成，不能改为失败");
            }
            if ("FAILED".equals(batch.status()) || "STARTED".equals(batch.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "重置批次当前状态不可回调");
            }
            if ("SUCCESS".equals(request.result())) {
                int updated = batchRepository.updateAgentSuccess(batch.id(), now, now, now);
                if (updated != 1) {
                    throw new ApiException(ErrorCode.STATE_CONFLICT, "重置批次状态并发冲突");
                }
                ResetBatchRow done = batchRepository.findByBatchId(batchId).orElseThrow();
                Map<String, Object> auditAfter = new LinkedHashMap<>();
                auditAfter.put("batch_id", batchId);
                auditAfter.put("status", "COMPLETED");
                auditAfter.put("phase", "AGENT");
                auditAfter.put("phase_b_finished_at", OpsSupport.instant(now));
                for (String storeId : parseStoreIds(done.storeIdsJson())) {
                    securityAuditService.recordStore(storeId, "USER", userId, SOURCE,
                            "RESET_BATCH", done.id(), "SIMULATOR_RESET_COMPLETED", null,
                            auditAfter);
                }
                if (parseStoreIds(done.storeIdsJson()).isEmpty()) {
                    securityAuditService.recordGlobal("SIMULATOR_RESET_COMPLETED", "USER", userId,
                            "RESET_BATCH", done.id(), null, auditAfter);
                }
                return toResponse(done);
            }
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("phase", "AGENT");
            error.put("error_summary", finalErrorSummary == null ? "AGENT_RESET_FAILED"
                    : finalErrorSummary);
            int updated = batchRepository.updateAgentFailed(batch.id(), now, now, toJson(error), now);
            if (updated != 1) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "重置批次状态并发冲突");
            }
            ResetBatchRow pending = batchRepository.findByBatchId(batchId).orElseThrow();
            Map<String, Object> auditAfter = new LinkedHashMap<>();
            auditAfter.put("batch_id", batchId);
            auditAfter.put("status", "AGENT_PENDING");
            auditAfter.put("phase", "AGENT");
            auditAfter.put("result", "FAILED");
            for (String storeId : parseStoreIds(pending.storeIdsJson())) {
                securityAuditService.recordStore(storeId, "USER", userId, SOURCE,
                        "RESET_BATCH", pending.id(), "SIMULATOR_RESET_AGENT_FAILED", null,
                        auditAfter);
            }
            return toResponse(pending);
        });
    }

    public ResetBatchResponse status(String userId, String batchIdRaw) {
        requirePlatformAdmin(userId);
        String batchId = batchIdRaw == null ? "" : batchIdRaw.trim();
        if (batchId.isEmpty() || batchId.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "batch_id 不能为空",
                    Map.of("field", "batch_id"));
        }
        ResetBatchRow row = batchRepository.findByBatchId(batchId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "重置批次不存在"));
        return toResponse(row);
    }

    private List<DemoSeedGenerator.StoreTarget> resolveTargets(List<String> requestedStoreIds) {
        if (requestedStoreIds != null) {
            Set<String> unique = new LinkedHashSet<>();
            for (String raw : requestedStoreIds) {
                if (raw == null || !OpsSupport.isUuid(raw.trim())) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "store_ids 必须为 UUID 数组",
                            Map.of("field", "store_ids"));
                }
                unique.add(raw.trim());
            }
            List<DemoSeedGenerator.StoreTarget> targets = new ArrayList<>();
            for (String id : unique) {
                targets.add(requireDemoStore(id));
            }
            return targets;
        }
        return jdbcTemplate.query(
                "SELECT id, owner_id FROM stores WHERE store_type = 'DEMO' AND deleted_at IS NULL "
                        + "ORDER BY created_at ASC, id ASC",
                (rs, rowNum) -> new DemoSeedGenerator.StoreTarget(rs.getString("id"),
                        rs.getString("owner_id")));
    }

    private DemoSeedGenerator.StoreTarget requireDemoStore(String storeId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, owner_id, store_type FROM stores WHERE id = ? AND deleted_at IS NULL",
                storeId);
        if (rows.isEmpty()) {
            throw new ApiException(ErrorCode.NOT_FOUND, "店铺不存在");
        }
        Map<String, Object> row = rows.get(0);
        if (!"DEMO".equals(String.valueOf(row.get("store_type")))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "仅允许重置 DEMO 店铺，禁止 EVAL/REAL",
                    Map.of("store_id", storeId));
        }
        return new DemoSeedGenerator.StoreTarget(storeId, String.valueOf(row.get("owner_id")));
    }

    private void clearStoreData(String storeId) {
        for (String table : CLEAR_TABLES) {
            jdbcTemplate.update("DELETE FROM " + table + " WHERE store_id = ?", storeId);
        }
    }

    private static void requirePlatformAdmin(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
    }

    private ResetBatchResponse toResponse(ResetBatchRow row) {
        return new ResetBatchResponse(row.id(), row.batchId(), row.scope(),
                parseStoreIds(row.storeIdsJson()), row.status(), row.requestedBy(),
                row.phaseAStartedAt(), row.phaseAFinishedAt(), row.phaseBStartedAt(),
                row.phaseBFinishedAt(), parseErrorJson(row.errorJson()));
    }

    private List<String> parseStoreIds(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (Exception ex) {
            return List.of();
        }
    }

    private Map<String, Object> parseErrorJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (Exception ex) {
            return null;
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "JSON 序列化失败");
        }
    }
}
