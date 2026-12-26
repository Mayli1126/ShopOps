package com.shopops.promotion.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.common.support.OpsSupport;
import com.shopops.promotion.dto.FlashSaleGrabRequest;
import com.shopops.promotion.dto.FlashSaleRecordResponse;
import com.shopops.promotion.repository.FlashSaleRepository;
import com.shopops.promotion.repository.PromotionRows.FlashActivityRow;
import com.shopops.promotion.repository.PromotionRows.FlashItemRow;
import com.shopops.promotion.repository.PromotionRows.FlashRecordRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** T18 consumer flash-sale grab (D27/ADR 0004): DB conditional stock, Redis placeholder/rate-limit only. */
@Service
public class FlashSaleGrabService {
    private final FlashSaleRepository repository;
    private final FlashSaleService flashSaleService;
    private final PromotionSupport promotionSupport;
    private final PromotionRedisGuard redisGuard;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public FlashSaleGrabService(FlashSaleRepository repository, FlashSaleService flashSaleService,
                                PromotionSupport promotionSupport, PromotionRedisGuard redisGuard,
                                HttpIdempotencyCoordinator idempotencyCoordinator,
                                ObjectMapper objectMapper,
                                PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.flashSaleService = flashSaleService;
        this.promotionSupport = promotionSupport;
        this.redisGuard = redisGuard;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public FlashSaleRecordResponse grab(String userId, String activityId, String itemId,
                                        String idempotencyKey, FlashSaleGrabRequest request) {
        validateIdempotencyKey(idempotencyKey);
        OpsSupport.requireUuidPath(activityId, "秒杀活动不存在");
        OpsSupport.requireUuidPath(itemId, "秒杀商品不存在");
        int quantity = request == null || request.quantity() == null ? 0 : request.quantity();
        if (quantity < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "quantity 必须大于等于 1",
                    Map.of("field", "quantity"));
        }
        String scope = "FS_GRAB:" + activityId + ":" + itemId + ":" + userId;
        String requestHash = sha256(activityId + ":" + itemId + ":" + quantity);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(null, scope,
                idempotencyKey, requestHash, "FLASH_SALE_RECORD");
        if (claim.replay()) {
            return parseStoredRecord(claim.responseBodyJson());
        }
        String placeholderKey = "shopops:v1:fs:idem:" + itemId + ":" + userId + ":"
                + idempotencyKey;
        String rateKey = "shopops:v1:fs:rl:" + itemId + ":" + userId;
        if (!redisGuard.allowRate(rateKey, 30, 10)) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw new ApiException(ErrorCode.RATE_LIMITED, "抢购请求过于频繁",
                    Map.of("retry_after_seconds", 1));
        }
        PromotionRedisGuard.Placeholder placeholder = redisGuard.acquirePlaceholder(
                placeholderKey, 60);
        if (!placeholder.proceed()) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw new ApiException(ErrorCode.RATE_LIMITED, "相同用户正在处理该商品抢购",
                    Map.of("retry_after_seconds", 1));
        }
        try {
            FlashSaleRecordResponse response = transactionTemplate.execute(tx -> grabInTx(userId,
                    activityId, itemId, quantity, idempotencyKey, scope));
            return response;
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        } finally {
            redisGuard.releasePlaceholder(placeholderKey, placeholder.acquired());
        }
    }

    private FlashSaleRecordResponse grabInTx(String userId, String activityId, String itemId,
                                             int quantity, String idempotencyKey, String scope) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        FlashActivityRow pre = repository.findActivityById(activityId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "秒杀活动不存在"));
        flashSaleService.syncStore(pre.storeId(), now);
        FlashActivityRow activity = repository.findActivityByIdForUpdate(activityId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "秒杀活动不存在"));
        enforceActivityWindow(activity, now);
        FlashItemRow item = repository.findItemByIdForUpdate(itemId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "秒杀商品不存在"));
        if (!activity.id().equals(item.activityId())) {
            throw new ApiException(ErrorCode.NOT_FOUND, "秒杀商品不存在");
        }
        if (item.remainingStock() <= 0) {
            throw new ApiException(ErrorCode.ACTIVITY_SOLD_OUT, ErrorCode.ACTIVITY_SOLD_OUT.description());
        }
        int used = repository.countUserActiveQuantity(item.id(), userId);
        if (used + quantity > item.perUserLimit()) {
            throw new ApiException(ErrorCode.PURCHASE_LIMIT_EXCEEDED,
                    ErrorCode.PURCHASE_LIMIT_EXCEEDED.description(),
                    Map.of("per_user_limit", item.perUserLimit(), "used", used,
                            "requested", quantity));
        }
        if (item.remainingStock() < quantity) {
            throw new ApiException(ErrorCode.ACTIVITY_SOLD_OUT, ErrorCode.ACTIVITY_SOLD_OUT.description());
        }
        int decremented = repository.decrementRemainingStock(item.id(), quantity, now);
        if (decremented != 1) {
            throw new ApiException(ErrorCode.ACTIVITY_SOLD_OUT, ErrorCode.ACTIVITY_SOLD_OUT.description());
        }
        String recordId = UuidV7.nextString();
        FlashRecordRow record = new FlashRecordRow(recordId, activity.storeId(), activity.id(),
                item.id(), userId, quantity, "PENDING_ORDER", null, idempotencyKey, 0L, now);
        repository.insertRecord(record);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("record_id", recordId);
        payload.put("activity_id", activity.id());
        payload.put("activity_item_id", item.id());
        payload.put("user_id", userId);
        payload.put("quantity", quantity);
        promotionSupport.emit("flash_sale.order.requested", activity.storeId(),
                "FLASH_SALE_RECORD", recordId, 1L, payload);
        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("record_id", recordId);
        auditAfter.put("activity_id", activity.id());
        auditAfter.put("activity_item_id", item.id());
        auditAfter.put("quantity", quantity);
        auditAfter.put("status", "PENDING_ORDER");
        auditAfter.put("remaining_stock", item.remainingStock() - quantity);
        promotionSupport.audit(activity.storeId(), userId, PromotionSupport.SOURCE_MALL_API,
                "FLASH_SALE_RECORD", recordId, "FLASH_SALE_GRABBED", null, auditAfter);
        FlashSaleRecordResponse response = FlashSaleService.toRecordResponse(record);
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 202, response,
                "FLASH_SALE_RECORD", recordId);
        return response;
    }

    private static void enforceActivityWindow(FlashActivityRow activity, LocalDateTime now) {
        String status = activity.status();
        if ("PAUSED".equals(status)) {
            throw new ApiException(ErrorCode.ACTIVITY_PAUSED, ErrorCode.ACTIVITY_PAUSED.description());
        }
        if ("ENDED".equals(status)) {
            throw new ApiException(ErrorCode.ACTIVITY_ENDED, ErrorCode.ACTIVITY_ENDED.description());
        }
        if (!Set.of("SCHEDULED", "ACTIVE").contains(status)) {
            throw new ApiException(ErrorCode.ACTIVITY_NOT_STARTED,
                    ErrorCode.ACTIVITY_NOT_STARTED.description());
        }
        if (now.isBefore(activity.startAt())) {
            throw new ApiException(ErrorCode.ACTIVITY_NOT_STARTED,
                    ErrorCode.ACTIVITY_NOT_STARTED.description());
        }
        if (!now.isBefore(activity.endAt())) {
            throw new ApiException(ErrorCode.ACTIVITY_ENDED, ErrorCode.ACTIVITY_ENDED.description());
        }
        if ("SCHEDULED".equals(status)) {
            throw new ApiException(ErrorCode.ACTIVITY_NOT_STARTED,
                    ErrorCode.ACTIVITY_NOT_STARTED.description());
        }
    }

    private FlashSaleRecordResponse parseStoredRecord(String json) {
        try {
            return objectMapper.readValue(json, FlashSaleRecordResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to parse stored grab response");
        }
    }

    private static void validateIdempotencyKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 长度须为 8-128",
                    Map.of("field", "Idempotency-Key"));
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
}
