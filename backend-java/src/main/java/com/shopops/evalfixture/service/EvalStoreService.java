package com.shopops.evalfixture.service;

import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.trace.TraceContextHolder;
import com.shopops.common.trace.TraceContextScope;
import com.shopops.evalfixture.dto.EvalOperationAccepted;
import com.shopops.evalfixture.dto.EvalStoreCreateRequest;
import com.shopops.evalfixture.dto.EvalStoreResult;
import com.shopops.seed.catalog.SeedCatalog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Creates and archives isolated EVAL stores; never touches DEMO/REAL stores. */
@Service
public class EvalStoreService {
    public static final String SOURCE = "EVAL_API";
    public static final String STORE_TYPE_EVAL = "EVAL";
    private static final Pattern SEED_VERSION = Pattern.compile("[A-Za-z0-9._-]{1,58}");

    private final JdbcTemplate jdbcTemplate;
    private final SeedCatalog seedCatalog;
    private final SecurityAuditService securityAuditService;
    private final TransactionTemplate transactionTemplate;

    public EvalStoreService(JdbcTemplate jdbcTemplate, SeedCatalog seedCatalog,
                            SecurityAuditService securityAuditService,
                            PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.seedCatalog = seedCatalog;
        this.securityAuditService = securityAuditService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public EvalStoreResult create(EvalStoreCreateRequest request) {
        try (TraceContextScope ignored = TraceContextScope.ensure("eval-store")) {
            return createInScope(request);
        }
    }

    private EvalStoreResult createInScope(EvalStoreCreateRequest request) {
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        String evalRunId = OpsSupport.requireUuid(request.evalRunId(), "eval_run_id");
        String seedVersion = request.seedVersion() == null || request.seedVersion().isBlank()
                ? "eval-v1" : request.seedVersion().trim();
        if (!SEED_VERSION.matcher(seedVersion).matches()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "seed_version 格式不合法",
                    Map.of("field", "seed_version"));
        }
        String storeName = request.storeName() == null || request.storeName().isBlank()
                ? "EVAL Store" : request.storeName().trim();
        if (storeName.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "store_name 长度不能超过 128",
                    Map.of("field", "store_name"));
        }
        String storeId = UuidV7.nextString();
        String ownerId = UuidV7.nextString();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        transactionTemplate.executeWithoutResult(tx -> {
            Timestamp ts = Timestamp.valueOf(now);
            String username = "eval_owner_" + storeId.replace("-", "").substring(0, 20);
            jdbcTemplate.update(
                    "INSERT INTO users (id, username, password_hash, nickname, status, platform_role, "
                            + "created_at, updated_at) VALUES (?, ?, '!eval-locked', 'EVAL System Owner', "
                            + "'ACTIVE', 'NONE', ?, ?)",
                    ownerId, username, ts, ts);
            jdbcTemplate.update(
                    "INSERT INTO stores (id, owner_id, name, timezone, status, store_type, seed_version, "
                            + "eval_run_id, created_at, updated_at) VALUES (?, ?, ?, 'Asia/Shanghai', "
                            + "'ACTIVE', 'EVAL', ?, ?, ?, ?)",
                    storeId, ownerId, storeName, seedVersion, evalRunId, ts, ts);
            jdbcTemplate.update(
                    "INSERT INTO store_members (id, store_id, user_id, role, status, created_at, updated_at) "
                            + "VALUES (?, ?, ?, 'STORE_ADMIN', 'ACTIVE', ?, ?)",
                    UuidV7.nextString(), storeId, ownerId, ts, ts);
            int configCount = insertDefaultConfigs(storeId, ownerId, now);
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("store_id", storeId);
            after.put("store_type", STORE_TYPE_EVAL);
            after.put("eval_run_id", evalRunId);
            after.put("seed_version", seedVersion);
            after.put("config_count", configCount);
            securityAuditService.recordStoreWithRun(storeId, "SYSTEM", null, SOURCE,
                    "EVAL_STORE", storeId, "EVAL_STORE_CREATED", null, after, null, null);
        });
        return new EvalStoreResult(storeId, STORE_TYPE_EVAL, evalRunId);
    }

    public EvalOperationAccepted cleanup(String storeIdRaw, String evalRunIdRaw) {
        try (TraceContextScope ignored = TraceContextScope.ensure("eval-store")) {
            return cleanupInScope(storeIdRaw, evalRunIdRaw);
        }
    }

    private EvalOperationAccepted cleanupInScope(String storeIdRaw, String evalRunIdRaw) {
        String storeId = OpsSupport.requireUuid(storeIdRaw, "store_id");
        StoreInfo store = findStore(storeId);
        if (store == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "店铺不存在");
        }
        if (!STORE_TYPE_EVAL.equals(store.storeType())) {
            throw new ApiException(ErrorCode.FORBIDDEN, "仅 EVAL 评测店铺可归档");
        }
        if (evalRunIdRaw != null && !evalRunIdRaw.isBlank()) {
            String expected = evalRunIdRaw.trim();
            if (store.evalRunId() != null && !store.evalRunId().equals(expected)) {
                throw new ApiException(ErrorCode.FORBIDDEN, "eval_run_id 与店铺不匹配");
            }
        }
        if (!"ARCHIVED".equals(store.status())) {
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            transactionTemplate.executeWithoutResult(tx -> {
                Timestamp ts = Timestamp.valueOf(now);
                jdbcTemplate.update(
                        "UPDATE stores SET status = 'ARCHIVED', deleted_at = COALESCE(deleted_at, ?), "
                                + "updated_at = ? WHERE id = ? AND store_type = 'EVAL'",
                        ts, ts, storeId);
                Map<String, Object> before = new LinkedHashMap<>();
                before.put("status", store.status());
                Map<String, Object> after = new LinkedHashMap<>();
                after.put("store_id", storeId);
                after.put("status", "ARCHIVED");
                after.put("eval_run_id", store.evalRunId());
                securityAuditService.recordStoreWithRun(storeId, "SYSTEM", null, SOURCE,
                        "EVAL_STORE", storeId, "EVAL_STORE_ARCHIVED", before, after, null, null);
            });
        }
        String traceId = TraceContextHolder.current().map(c -> c.traceId()).orElse(null);
        return new EvalOperationAccepted(storeId, "ARCHIVED", traceId);
    }

    public int insertDefaultConfigs(String storeId, String ownerId, LocalDateTime now) {
        int count = 0;
        Timestamp ts = Timestamp.valueOf(now);
        for (Map.Entry<String, String> entry : seedCatalog.configJsonByType().entrySet()) {
            jdbcTemplate.update(
                    "INSERT INTO store_configs (id, store_id, config_type, config_json, version, "
                            + "updated_by, created_at, updated_at) VALUES (?, ?, ?, ?, 0, ?, ?, ?) "
                            + "ON DUPLICATE KEY UPDATE config_json = VALUES(config_json), "
                            + "version = version + 1, updated_at = VALUES(updated_at)",
                    UuidV7.nextString(), storeId, entry.getKey(), entry.getValue(), ownerId, ts, ts);
            count++;
        }
        return count;
    }

    public StoreInfo requireEvalStore(String storeIdRaw, boolean allowArchived) {
        String storeId = OpsSupport.requireUuid(storeIdRaw, "store_id");
        StoreInfo store = findStore(storeId);
        if (store == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "店铺不存在");
        }
        if (!STORE_TYPE_EVAL.equals(store.storeType())) {
            throw new ApiException(ErrorCode.FORBIDDEN, "仅 EVAL 评测店铺允许该操作");
        }
        if (!allowArchived && ("ARCHIVED".equals(store.status()) || store.deletedAt() != null)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "EVAL 店铺已归档");
        }
        return store;
    }

    public StoreInfo findStore(String storeId) {
        return jdbcTemplate.query(
                        "SELECT id, owner_id, name, timezone, status, store_type, seed_version, "
                                + "eval_run_id, deleted_at FROM stores WHERE id = ?",
                        (rs, rowNum) -> {
                            Timestamp deleted = rs.getTimestamp("deleted_at");
                            return new StoreInfo(rs.getString("id"), rs.getString("owner_id"),
                                    rs.getString("name"), rs.getString("timezone"),
                                    rs.getString("status"), rs.getString("store_type"),
                                    rs.getString("seed_version"), rs.getString("eval_run_id"),
                                    deleted == null ? null : deleted.toLocalDateTime());
                        }, storeId)
                .stream().findFirst().orElse(null);
    }

    public record StoreInfo(String id, String ownerId, String name, String timezone,
                            String status, String storeType, String seedVersion, String evalRunId,
                            LocalDateTime deletedAt) {
    }
}
