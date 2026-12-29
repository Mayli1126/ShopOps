package com.shopops.promotion.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.trace.TraceContextScope;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.promotion.dto.FlashSaleActivityResponse;
import com.shopops.promotion.dto.FlashSaleCreateRequest;
import com.shopops.promotion.dto.FlashSaleGrabRequest;
import com.shopops.promotion.dto.FlashSaleItemInput;
import com.shopops.promotion.dto.FlashSaleItemResponse;
import com.shopops.promotion.dto.FlashSaleRecordResponse;
import com.shopops.promotion.dto.FlashSaleUpdateRequest;
import com.shopops.promotion.repository.FlashSaleRepository;
import com.shopops.promotion.repository.PromotionRows.FlashActivityRow;
import com.shopops.promotion.repository.PromotionRows.FlashItemRow;
import com.shopops.promotion.repository.PromotionRows.FlashRecordRow;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** T18 flash sale ops/mall queries, draft CRUD, manual transitions and shared state helpers. */
@Service
public class FlashSaleService {
    public static final Set<String> STATUSES = Set.of("DRAFT", "PENDING_REVIEW", "APPROVED",
            "REJECTED", "SCHEDULED", "ACTIVE", "PAUSED", "ENDED");
    public static final Set<String> PUBLIC_STATUSES = Set.of("SCHEDULED", "ACTIVE", "PAUSED");
    public static final Set<String> VISIBLE_STATUSES = Set.of("SCHEDULED", "ACTIVE", "PAUSED",
            "ENDED");

    private final FlashSaleRepository repository;
    private final OpsSupport opsSupport;
    private final PromotionSupport promotionSupport;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final TransactionTemplate transactionTemplate;

    public FlashSaleService(FlashSaleRepository repository, OpsSupport opsSupport,
                            PromotionSupport promotionSupport, JdbcTemplate jdbcTemplate,
                            ObjectMapper objectMapper,
                            HttpIdempotencyCoordinator idempotencyCoordinator,
                            PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.opsSupport = opsSupport;
        this.promotionSupport = promotionSupport;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public PageResult<FlashSaleActivityResponse> listOps(String userId, String storeId,
                                                         String statusRaw, Integer page,
                                                         Integer pageSize, String sortRaw) {
        opsSupport.requireRead(userId, storeId);
        String status = OpsSupport.validateEnum(statusRaw, "status", STATUSES, true);
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        String sort = OpsSupport.validateSort(sortRaw);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        syncStore(storeId, now);
        long total = repository.countActivities(storeId, status);
        List<FlashSaleActivityResponse> items = repository
                .listActivities(storeId, status, sort, query.pageSize(), query.offset())
                .stream().map(row -> toActivityResponse(row, false, false)).toList();
        return PageResult.of(items, total, query);
    }

    public FlashSaleActivityResponse create(String userId, String storeId,
                                            FlashSaleCreateRequest request) {
        opsSupport.requireWriteRole(userId, storeId);
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        String name = validateName(request.name());
        LocalDateTime startAt = OpsSupport.parseDateTime(request.startAt(), "start_at");
        LocalDateTime endAt = OpsSupport.parseDateTime(request.endAt(), "end_at");
        validateWindow(startAt, endAt, false);
        List<FlashSaleItemInput> itemInputs = validateItemInputs(storeId, request.items());
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String activityId = UuidV7.nextString();
        FlashSaleActivityResponse response = transactionTemplate.execute(tx -> {
            FlashActivityRow activity = new FlashActivityRow(activityId, storeId, name, "DRAFT",
                    startAt, endAt, null, 0L, userId, now, now);
            repository.insertActivity(activity);
            insertItems(activityId, storeId, itemInputs);
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("activity_id", activityId);
            after.put("name", name);
            after.put("status", "DRAFT");
            after.put("start_at", OpsSupport.instant(startAt));
            after.put("end_at", OpsSupport.instant(endAt));
            after.put("item_count", itemInputs.size());
            promotionSupport.audit(storeId, userId, PromotionSupport.SOURCE_OPS_API,
                    "FLASH_SALE_ACTIVITY", activityId, "FLASH_SALE_CREATED", null, after);
            return toActivityResponse(activity, false, false);
        });
        return response;
    }

    public FlashSaleActivityResponse getOps(String userId, String storeId, String id) {
        opsSupport.requireRead(userId, storeId);
        OpsSupport.requireUuidPath(id, "秒杀活动不存在");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        syncStore(storeId, now);
        FlashActivityRow activity = repository.findActivityById(id).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "秒杀活动不存在"));
        if (!storeId.equals(activity.storeId())) {
            opsSupport.crossStore(userId, activity.storeId(), "flash_sale_belongs_to_other_store",
                    "/api/ops/flash-sales/" + id);
        }
        return toActivityResponse(activity, true, true);
    }

    public FlashSaleActivityResponse update(String userId, String storeId, String id,
                                            FlashSaleUpdateRequest request) {
        opsSupport.requireWriteRole(userId, storeId);
        OpsSupport.requireUuidPath(id, "秒杀活动不存在");
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        if (request.expectedVersion() != null && request.expectedVersion() < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "expected_version 不能为负",
                    Map.of("field", "expected_version"));
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        return transactionTemplate.execute(tx -> {
            FlashActivityRow activity = repository.findActivityByIdForUpdate(id).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "秒杀活动不存在"));
            if (!storeId.equals(activity.storeId())) {
                opsSupport.crossStore(userId, activity.storeId(),
                        "flash_sale_belongs_to_other_store", "/api/ops/flash-sales/" + id);
            }
            if (!"DRAFT".equals(activity.status()) && !"REJECTED".equals(activity.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "仅 DRAFT/REJECTED 活动可编辑",
                        Map.of("status", activity.status()));
            }
            if (request.expectedVersion() != null
                    && request.expectedVersion() != activity.version()) {
                throw new ApiException(ErrorCode.VERSION_CONFLICT, "秒杀活动版本已变化",
                        Map.of("current_version", activity.version()));
            }
            String name = request.name() == null ? activity.name() : validateName(request.name());
            LocalDateTime startAt = request.startAt() == null ? activity.startAt()
                    : OpsSupport.parseDateTime(request.startAt(), "start_at");
            LocalDateTime endAt = request.endAt() == null ? activity.endAt()
                    : OpsSupport.parseDateTime(request.endAt(), "end_at");
            validateWindow(startAt, endAt, false);
            List<FlashSaleItemInput> itemInputs = null;
            if (request.items() != null) {
                itemInputs = validateItemInputs(storeId, request.items());
            }
            int updated = repository.updateActivityTerms(id, activity.version(), name, startAt,
                    endAt, now);
            if (updated != 1) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "秒杀活动状态或版本并发冲突");
            }
            if (itemInputs != null) {
                repository.deleteItems(id);
                insertItems(id, storeId, itemInputs);
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", activity.status());
            before.put("name", activity.name());
            before.put("version", activity.version());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("activity_id", id);
            after.put("status", "DRAFT");
            after.put("name", name);
            after.put("version", activity.version() + 1);
            after.put("start_at", OpsSupport.instant(startAt));
            after.put("end_at", OpsSupport.instant(endAt));
            if (itemInputs != null) {
                after.put("item_count", itemInputs.size());
            }
            promotionSupport.audit(storeId, userId, PromotionSupport.SOURCE_OPS_API,
                    "FLASH_SALE_ACTIVITY", id, "FLASH_SALE_UPDATED", before, after);
            return toActivityResponse(repository.findActivityById(id).orElseThrow(), false, false);
        });
    }

    public FlashSaleActivityResponse manualTransition(String userId, String storeId, String id,
                                                      String action, String idempotencyKey) {
        opsSupport.requireWriteRole(userId, storeId);
        OpsSupport.requireUuidPath(id, "秒杀活动不存在");
        String normalized = action == null ? "" : action.trim();
        if (!Set.of("pause", "resume", "end").contains(normalized)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "未知操作");
        }
        String scope = "POST:/api/ops/flash-sales/" + id + "/" + normalized + ":" + userId;
        boolean useIdempotency = idempotencyKey != null && !idempotencyKey.isBlank();
        String hash = sha256("flash-sale:" + normalized + ":" + id);
        if (useIdempotency) {
            HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(storeId, scope,
                    idempotencyKey, hash, "FLASH_SALE_ACTIVITY");
            if (claim.replay()) {
                return parseStoredActivity(claim.responseBodyJson());
            }
        }
        try {
            FlashSaleActivityResponse response = transactionTemplate.execute(tx ->
                    transitionInTx(userId, storeId, id, normalized, scope, idempotencyKey,
                            useIdempotency));
            return response;
        } catch (RuntimeException ex) {
            if (useIdempotency) {
                idempotencyCoordinator.fail(scope, idempotencyKey);
            }
            throw ex;
        }
    }

    private FlashSaleActivityResponse transitionInTx(String userId, String storeId, String id,
                                                     String action, String scope,
                                                     String idempotencyKey, boolean useIdempotency) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        FlashActivityRow activity = repository.findActivityByIdForUpdate(id).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "秒杀活动不存在"));
        if (!storeId.equals(activity.storeId())) {
            opsSupport.crossStore(userId, activity.storeId(), "flash_sale_belongs_to_other_store",
                    "/api/ops/flash-sales/" + id);
        }
        String fromStatus = activity.status();
        String toStatus;
        if ("pause".equals(action)) {
            if (!"ACTIVE".equals(fromStatus)) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "仅 ACTIVE 活动可暂停",
                        Map.of("status", fromStatus));
            }
            toStatus = "PAUSED";
        } else if ("resume".equals(action)) {
            if (!"PAUSED".equals(fromStatus)) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "仅 PAUSED 活动可恢复",
                        Map.of("status", fromStatus));
            }
            if (!activity.endAt().isAfter(now)) {
                throw new ApiException(ErrorCode.ACTIVITY_ENDED, "活动已到结束时间",
                        Map.of("field", "end_at"));
            }
            toStatus = "ACTIVE";
        } else {
            if (!Set.of("SCHEDULED", "ACTIVE", "PAUSED").contains(fromStatus)) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "当前活动状态不可结束",
                        Map.of("status", fromStatus));
            }
            toStatus = "ENDED";
        }
        if ("ENDED".equals(toStatus)) {
            endLockedActivity(activity, userId, PromotionSupport.SOURCE_OPS_API, now);
        } else {
            int updated = repository.updateActivityStatus(id, activity.version(), fromStatus,
                    toStatus, null, now);
            if (updated != 1) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "秒杀活动状态并发冲突");
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", fromStatus);
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("activity_id", id);
            after.put("status", toStatus);
            after.put("version", activity.version() + 1);
            after.put("changed_at", OpsSupport.instant(now));
            promotionSupport.audit(storeId, userId, PromotionSupport.SOURCE_OPS_API,
                    "FLASH_SALE_ACTIVITY", id, "FLASH_SALE_" + action.toUpperCase(), before, after);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("activity_id", id);
            payload.put("status", toStatus);
            promotionSupport.emit("flash_sale.activity.changed", storeId, "FLASH_SALE_ACTIVITY",
                    id, activity.version() + 1, payload);
        }
        FlashActivityRow latest = repository.findActivityById(id).orElseThrow();
        FlashSaleActivityResponse response = toActivityResponse(latest, true, true);
        if (useIdempotency) {
            idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 200, response,
                    "FLASH_SALE_ACTIVITY", id);
        }
        return response;
    }

    /** Releases unallocated remaining stock (FLASH_UNLOCK) and marks activity ENDED. Caller tx + lock. */
    public long endLockedActivity(FlashActivityRow activity, String actorId, String source,
                                  LocalDateTime now) {
        List<FlashItemRow> items = repository.listItems(activity.id());
        long released = 0L;
        for (FlashItemRow item : items) {
            if (item.remainingStock() > 0) {
                if (!promotionSupport.tryUnlockInventory(activity.storeId(), item.skuId(),
                        item.remainingStock(), activity.id(), actorId, source, now)) {
                    throw new ApiException(ErrorCode.INVENTORY_INCONSISTENT, "秒杀锁定库存不一致",
                            Map.of("sku_id", item.skuId()));
                }
                repository.zeroRemainingStock(item.id(), item.remainingStock(), now);
                released += item.remainingStock();
            }
        }
        int updated = repository.updateActivityStatusByStatuses(activity.id(),
                List.of("SCHEDULED", "ACTIVE", "PAUSED"), "ENDED", now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "秒杀活动状态并发冲突");
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", activity.status());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("activity_id", activity.id());
        after.put("status", "ENDED");
        after.put("released_stock", released);
        after.put("version", activity.version() + 1);
        after.put("changed_at", OpsSupport.instant(now));
        promotionSupport.audit(activity.storeId(), actorId, source, "FLASH_SALE_ACTIVITY",
                activity.id(), "FLASH_SALE_ENDED", before, after);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("activity_id", activity.id());
        payload.put("status", "ENDED");
        promotionSupport.emit("flash_sale.activity.changed", activity.storeId(),
                "FLASH_SALE_ACTIVITY", activity.id(), activity.version() + 1, payload);
        return activity.version() + 1;
    }

    /** Synchronizes SCHEDULED->ACTIVE and auto-END for one store (DB time authoritative). */
    public void syncStore(String storeId, LocalDateTime now) {
        try (TraceContextScope traceScope = TraceContextScope.ensure("sched-flash-state")) {
            try {
                transactionTemplate.executeWithoutResult(tx -> {
                    for (FlashActivityRow row : repository.listByStatusAndStartBefore("SCHEDULED",
                            now)) {
                        if (!storeId.equals(row.storeId())) {
                            continue;
                        }
                        int updated = repository.updateActivityStatus(row.id(), row.version(),
                                "SCHEDULED", "ACTIVE", null, now);
                        if (updated == 1) {
                            Map<String, Object> before = new LinkedHashMap<>();
                            before.put("status", "SCHEDULED");
                            Map<String, Object> after = new LinkedHashMap<>();
                            after.put("activity_id", row.id());
                            after.put("status", "ACTIVE");
                            after.put("version", row.version() + 1);
                            promotionSupport.audit(storeId, null, PromotionSupport.SOURCE_FLASH_STATE,
                                    "FLASH_SALE_ACTIVITY", row.id(), "FLASH_SALE_ACTIVATED", before,
                                    after);
                            Map<String, Object> payload = new LinkedHashMap<>();
                            payload.put("activity_id", row.id());
                            payload.put("status", "ACTIVE");
                            promotionSupport.emit("flash_sale.activity.changed", storeId,
                                    "FLASH_SALE_ACTIVITY", row.id(), row.version() + 1, payload);
                        }
                    }
                    for (FlashActivityRow row : repository.listDueToEnd(now)) {
                        if (!storeId.equals(row.storeId())) {
                            continue;
                        }
                        FlashActivityRow locked = repository.findActivityByIdForUpdate(row.id())
                                .orElse(null);
                        if (locked == null || !Set.of("SCHEDULED", "ACTIVE", "PAUSED")
                                .contains(locked.status())) {
                            continue;
                        }
                        endLockedActivity(locked, null, PromotionSupport.SOURCE_FLASH_STATE, now);
                    }
                });
            } catch (RuntimeException ignored) {
                // best-effort lazy state sync; DB state remains authoritative and retried next call
            }
        }
    }

    public PageResult<FlashSaleActivityResponse> listMall(String storeIdRaw, Integer page,
                                                          Integer pageSize, String sortRaw) {
        String storeId = OpsSupport.requireUuid(storeIdRaw, "store_id");
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        String sort = OpsSupport.validateSort(sortRaw);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        syncStore(storeId, now);
        long total = repository.countPublicActivities(storeId, now);
        List<FlashSaleActivityResponse> items = repository
                .listPublicActivities(storeId, now, sort, query.pageSize(), query.offset())
                .stream().map(row -> toActivityResponse(row, false, false)).toList();
        return PageResult.of(items, total, query);
    }

    public FlashSaleActivityResponse getMall(String userId, String activityId) {
        OpsSupport.requireUuidPath(activityId, "秒杀活动不存在");
        FlashActivityRow pre = repository.findActivityById(activityId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "秒杀活动不存在"));
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        syncStore(pre.storeId(), now);
        FlashActivityRow activity = repository.findActivityById(activityId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "秒杀活动不存在"));
        if (!VISIBLE_STATUSES.contains(activity.status())) {
            throw new ApiException(ErrorCode.NOT_FOUND, "秒杀活动不存在");
        }
        return toActivityResponse(activity, true, false);
    }

    public FlashSaleRecordResponse getRecord(String userId, String recordId) {
        OpsSupport.requireUuidPath(recordId, "抢购记录不存在");
        FlashRecordRow record = repository.findRecordById(recordId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "抢购记录不存在"));
        if (!record.userId().equals(userId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "抢购记录不存在");
        }
        return toRecordResponse(record);
    }

    public FlashSaleActivityResponse toActivityResponse(FlashActivityRow activity,
                                                        boolean enrichItems,
                                                        boolean includeDetail) {
        List<FlashItemRow> itemRows = repository.listItems(activity.id());
        Map<String, SkuInfo> skuInfos = enrichItems ? loadSkuInfo(itemRows) : Map.of();
        List<FlashSaleItemResponse> items = itemRows.stream().map(item -> toItemResponse(item,
                skuInfos.get(item.skuId()))).toList();
        List<FlashSaleRecordResponse> records = null;
        Map<String, Object> statistics = null;
        Map<String, Object> recordsSummary = null;
        if (includeDetail) {
            records = repository.listRecordsByActivity(activity.id()).stream()
                    .map(FlashSaleService::toRecordResponse).toList();
            statistics = buildStatistics(activity, itemRows, records);
            recordsSummary = new LinkedHashMap<>(statistics);
        }
        return new FlashSaleActivityResponse(activity.id(), activity.storeId(), activity.name(),
                activity.status(), activity.startAt(), activity.endAt(), activity.approvalId(),
                activity.version(), items, activity.createdAt(), records, statistics, statistics,
                recordsSummary);
    }

    public static FlashSaleItemResponse toItemResponse(FlashItemRow item, SkuInfo skuInfo) {
        return new FlashSaleItemResponse(item.id(), item.activityId(), item.skuId(),
                item.salePriceCents(), item.activityStock(), item.remainingStock(),
                item.perUserLimit(), item.allowCoupon(), item.soldOutAt(), item.version(),
                skuInfo == null ? null : skuInfo.skuCode(),
                skuInfo == null ? null : skuInfo.productTitle(),
                skuInfo == null ? null : skuInfo.specJson());
    }

    public static FlashSaleRecordResponse toRecordResponse(FlashRecordRow record) {
        return new FlashSaleRecordResponse(record.id(), record.storeId(), record.activityId(),
                record.activityItemId(), record.userId(), record.quantity(), record.status(),
                record.orderId(), record.idempotencyKey(), record.createdAt());
    }

    private Map<String, Object> buildStatistics(FlashActivityRow activity,
                                                List<FlashItemRow> items,
                                                List<FlashSaleRecordResponse> records) {
        int totalStock = items.stream().mapToInt(FlashItemRow::activityStock).sum();
        int remaining = items.stream().mapToInt(FlashItemRow::remainingStock).sum();
        Map<String, Integer> statusCounts = new LinkedHashMap<>();
        Map<String, Integer> statusQuantity = new LinkedHashMap<>();
        for (String status : List.of("PENDING_ORDER", "ORDER_CREATED", "PAID", "FAILED",
                "EXPIRED", "CANCELLED")) {
            statusCounts.put(status, 0);
            statusQuantity.put(status, 0);
        }
        for (FlashSaleRecordResponse record : records) {
            statusCounts.merge(record.status(), 1, Integer::sum);
            statusQuantity.merge(record.status(), record.quantity(), Integer::sum);
        }
        long paidGmv = 0L;
        Map<String, Long> priceByItem = new LinkedHashMap<>();
        for (FlashItemRow item : items) {
            priceByItem.put(item.id(), item.salePriceCents());
        }
        for (FlashSaleRecordResponse record : records) {
            if ("PAID".equals(record.status())) {
                paidGmv += priceByItem.getOrDefault(record.activityItemId(), 0L) * record.quantity();
            }
        }
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("activity_id", activity.id());
        stats.put("status", activity.status());
        stats.put("total_stock", totalStock);
        stats.put("remaining_stock", remaining);
        stats.put("sold_quantity", Math.max(0, totalStock - remaining));
        stats.put("record_count", records.size());
        stats.put("pending_order_count", statusCounts.get("PENDING_ORDER"));
        stats.put("order_created_count", statusCounts.get("ORDER_CREATED"));
        stats.put("order_created_quantity", statusQuantity.get("ORDER_CREATED"));
        stats.put("paid_count", statusCounts.get("PAID"));
        stats.put("paid_quantity", statusQuantity.get("PAID"));
        stats.put("failed_count", statusCounts.get("FAILED"));
        stats.put("cancelled_count", statusCounts.get("CANCELLED"));
        stats.put("expired_count", statusCounts.get("EXPIRED"));
        stats.put("paid_gmv_cents", paidGmv);
        stats.put("status_counts", statusCounts);
        stats.put("status_quantities", statusQuantity);
        stats.put("grab_count", records.size());
        stats.put("grab_quantity", statusQuantity.values().stream().mapToInt(Integer::intValue).sum());
        stats.put("order_count", statusCounts.get("ORDER_CREATED") + statusCounts.get("PAID"));
        stats.put("paid_order_count", statusCounts.get("PAID"));
        stats.put("gmv_cents", paidGmv);
        Map<String, Object> refundStats = loadFlashRefundStats(activity);
        stats.putAll(refundStats);
        java.time.LocalDateTime firstSoldOut = items.stream()
                .map(FlashItemRow::soldOutAt).filter(java.util.Objects::nonNull)
                .min(java.time.LocalDateTime::compareTo).orElse(null);
        stats.put("sold_out_at", firstSoldOut == null ? null : OpsSupport.instant(firstSoldOut));
        return stats;
    }

    private Map<String, Object> loadFlashRefundStats(FlashActivityRow activity) {
        Map<String, Object> result = new LinkedHashMap<>();
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM refunds r JOIN orders o ON o.id = r.order_id "
                        + "AND o.store_id = r.store_id WHERE o.store_id = ? AND r.status = 'SUCCEEDED' "
                        + "AND EXISTS (SELECT 1 FROM order_items oi WHERE oi.order_id = o.id "
                        + "AND oi.activity_id = ?)", Long.class, activity.storeId(), activity.id());
        Long amount = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(r.amount_cents), 0) FROM refunds r JOIN orders o ON o.id = r.order_id "
                        + "AND o.store_id = r.store_id WHERE o.store_id = ? AND r.status = 'SUCCEEDED' "
                        + "AND EXISTS (SELECT 1 FROM order_items oi WHERE oi.order_id = o.id "
                        + "AND oi.activity_id = ?)", Long.class, activity.storeId(), activity.id());
        result.put("refund_count", count == null ? 0L : count);
        result.put("refund_amount_cents", amount == null ? 0L : amount);
        return result;
    }

    private Map<String, SkuInfo> loadSkuInfo(List<FlashItemRow> items) {
        Map<String, SkuInfo> result = new HashMap<>();
        for (FlashItemRow item : items) {
            if (result.containsKey(item.skuId())) {
                continue;
            }
            List<SkuInfo> rows = jdbcTemplate.query(
                    "SELECT s.sku_code, s.spec_json, p.title AS product_title "
                            + "FROM product_skus s LEFT JOIN products p ON p.id = s.product_id "
                            + "WHERE s.id = ? AND s.store_id = ?",
                    (rs, rowNum) -> new SkuInfo(rs.getString("sku_code"),
                            rs.getString("product_title"), parseJson(rs.getString("spec_json"))),
                    item.skuId(), item.storeId());
            if (!rows.isEmpty()) {
                result.put(item.skuId(), rows.get(0));
            }
        }
        return result;
    }

    private Object parseJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(raw, Object.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private void insertItems(String activityId, String storeId,
                             List<FlashSaleItemInput> itemInputs) {
        for (FlashSaleItemInput input : itemInputs) {
            long salePrice = input.salePriceCents() == null ? -1 : input.salePriceCents();
            if (salePrice < 0) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "sale_price_cents 必须为非负整数",
                        Map.of("field", "items.sale_price_cents"));
            }
            int stock = input.activityStock() == null ? 0 : input.activityStock();
            int limit = input.perUserLimit() == null ? 0 : input.perUserLimit();
            FlashItemRow item = new FlashItemRow(UuidV7.nextString(), activityId, storeId,
                    input.skuId().trim(), salePrice, stock, stock, limit,
                    Boolean.TRUE.equals(input.allowCoupon()), null, 0L);
            repository.insertItem(item);
        }
    }

    private List<FlashSaleItemInput> validateItemInputs(String storeId,
                                                        List<FlashSaleItemInput> items) {
        if (items == null || items.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "items 不能为空",
                    Map.of("field", "items"));
        }
        Set<String> seen = new LinkedHashSet<>();
        List<FlashSaleItemInput> normalized = new ArrayList<>();
        for (FlashSaleItemInput input : items) {
            if (input == null) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "items 含空条目",
                        Map.of("field", "items"));
            }
            String skuId = input.skuId() == null ? null : input.skuId().trim();
            if (skuId == null || !OpsSupport.isUuid(skuId)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "sku_id 必须为 UUID",
                        Map.of("field", "items.sku_id"));
            }
            if (!seen.add(skuId)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "活动商品 SKU 不能重复",
                        Map.of("field", "items.sku_id"));
            }
            if (input.salePriceCents() == null || input.salePriceCents() < 0) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "sale_price_cents 必须为非负整数",
                        Map.of("field", "items.sale_price_cents"));
            }
            if (input.activityStock() == null || input.activityStock() < 1) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "activity_stock 必须大于等于 1",
                        Map.of("field", "items.activity_stock"));
            }
            if (input.perUserLimit() == null || input.perUserLimit() < 1) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "per_user_limit 必须大于等于 1",
                        Map.of("field", "items.per_user_limit"));
            }
            long currentPrice = validateSku(storeId, skuId);
            if (input.salePriceCents() > currentPrice) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "秒杀价不能高于当前 SKU 售价",
                        Map.of("field", "items.sale_price_cents", "sku_id", skuId,
                                "current_price_cents", currentPrice));
            }
            normalized.add(new FlashSaleItemInput(skuId, input.salePriceCents(),
                    input.activityStock(), input.perUserLimit(),
                    Boolean.TRUE.equals(input.allowCoupon())));
        }
        return normalized;
    }

    private long validateSku(String storeId, String skuId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT s.store_id, s.price_cents, s.status, s.deleted_at, "
                        + "p.status AS product_status, p.deleted_at AS product_deleted_at "
                        + "FROM product_skus s LEFT JOIN products p ON p.id = s.product_id "
                        + "WHERE s.id = ?", skuId);
        if (rows.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "SKU 不存在",
                    Map.of("field", "items.sku_id", "sku_id", skuId));
        }
        Map<String, Object> row = rows.get(0);
        if (!storeId.equals(String.valueOf(row.get("store_id")))) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "SKU 不属于当前店铺",
                    Map.of("field", "items.sku_id", "sku_id", skuId));
        }
        if (row.get("deleted_at") != null || row.get("product_deleted_at") != null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "SKU 已删除",
                    Map.of("field", "items.sku_id", "sku_id", skuId));
        }
        if (!"ACTIVE".equals(String.valueOf(row.get("status")))) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "SKU 不可用",
                    Map.of("field", "items.sku_id", "sku_id", skuId));
        }
        return ((Number) row.get("price_cents")).longValue();
    }

    private static String validateName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty() || name.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "活动名称长度须为 1-128",
                    Map.of("field", "name"));
        }
        return name;
    }

    private static void validateWindow(LocalDateTime startAt, LocalDateTime endAt,
                                       boolean requireFuture) {
        if (!endAt.isAfter(startAt)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "end_at 必须晚于 start_at",
                    Map.of("field", "end_at"));
        }
        if (requireFuture && !startAt.isAfter(LocalDateTime.now(ZoneOffset.UTC))) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "开始时间必须晚于当前时间",
                    Map.of("field", "start_at"));
        }
    }

    private FlashSaleActivityResponse parseStoredActivity(String json) {
        try {
            return objectMapper.readValue(json, FlashSaleActivityResponse.class);
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to parse stored response");
        }
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    public record SkuInfo(String skuCode, String productTitle, Object specJson) {
    }
}
