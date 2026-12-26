package com.shopops.promotion.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.promotion.repository.FlashSaleRepository;
import com.shopops.promotion.repository.PromotionRows.CouponRow;
import com.shopops.promotion.repository.PromotionRows.FlashActivityRow;
import com.shopops.promotion.repository.PromotionRows.FlashItemRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared helpers for T18 promotion services and ActionHandlers. */
@Component
public class PromotionSupport {
    public static final String SOURCE_APPROVAL_WORKER = "APPROVAL_WORKER";
    public static final String SOURCE_OPS_API = "OPS_API";
    public static final String SOURCE_MALL_API = "MALL_API";
    public static final String SOURCE_FLASH_WORKER = "FLASH_WORKER";
    public static final String SOURCE_FLASH_STATE = "FLASH_STATE";
    public static final String SOURCE_ORDER_CANCEL = "ORDER_CANCEL";
    public static final String SOURCE_COUPON = "COUPON";
    public static final String SOURCE_PAYMENT = "PAYMENT_CALLBACK";
    public static final String SOURCE_REFUND = "REFUND_CALLBACK";

    private final FlashSaleRepository flashSaleRepository;
    private final JdbcTemplate jdbcTemplate;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final ObjectMapper objectMapper;

    public PromotionSupport(FlashSaleRepository flashSaleRepository, JdbcTemplate jdbcTemplate,
                            SecurityAuditService securityAuditService,
                            OutboxEventService outboxEventService, ObjectMapper objectMapper) {
        this.flashSaleRepository = flashSaleRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.objectMapper = objectMapper;
    }

    public FlashSaleRepository flashRepository() {
        return flashSaleRepository;
    }

    public ObjectMapper mapper() {
        return objectMapper;
    }

    public void audit(String storeId, String actorId, String source, String bizType, String bizId,
                      String action, Map<String, Object> before, Map<String, Object> after) {
        securityAuditService.recordStore(storeId, actorId == null ? "SYSTEM" : "USER", actorId,
                source, bizType, bizId, action, before, after);
    }

    public void emit(String eventType, String storeId, String aggregateType, String aggregateId,
                     long aggregateVersion, Map<String, Object> payload) {
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), eventType, storeId,
                aggregateType, aggregateId, aggregateVersion, payload, null));
    }

    public void emitFlashChanged(String storeId, FlashActivityRow activity, long version) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("activity_id", activity.id());
        payload.put("status", activity.status());
        emit("flash_sale.activity.changed", storeId, "FLASH_SALE_ACTIVITY", activity.id(),
                version, payload);
    }

    public void emitFlashRecordUpdated(String storeId, String recordId, String status,
                                       String orderId, long version) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("record_id", recordId);
        payload.put("status", status);
        payload.put("order_id", orderId);
        emit("flash_sale.record.updated", storeId, "FLASH_SALE_RECORD", recordId, version, payload);
    }

    public void emitCouponChanged(String storeId, String couponId, String status, long version) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("coupon_id", couponId);
        payload.put("status", status);
        emit("coupon.changed", storeId, "COUPON", couponId, version, payload);
    }

    public void emitCouponClaimed(String storeId, String couponId, String userCouponId,
                                  String userId, long version) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("coupon_id", couponId);
        payload.put("user_coupon_id", userCouponId);
        payload.put("user_id", userId);
        emit("coupon.claimed", storeId, "USER_COUPON", userCouponId, version, payload);
    }

    public void emitCouponUsed(String storeId, String couponId, String userCouponId, String orderId,
                               long version) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("coupon_id", couponId);
        payload.put("user_coupon_id", userCouponId);
        payload.put("order_id", orderId);
        emit("coupon.used", storeId, "USER_COUPON", userCouponId, version, payload);
    }

    public void emitCouponReleased(String storeId, String couponId, String userCouponId,
                                   String orderId, long version) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("coupon_id", couponId);
        payload.put("user_coupon_id", userCouponId);
        payload.put("order_id", orderId);
        emit("coupon.released", storeId, "USER_COUPON", userCouponId, version, payload);
    }

    public ObjectNode flashTermsSnapshot(FlashActivityRow activity, List<FlashItemRow> items) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("activity_id", activity.id());
        node.put("name", activity.name());
        node.put("start_at", activity.startAt().toString());
        node.put("end_at", activity.endAt().toString());
        ArrayNode array = node.putArray("items");
        for (FlashItemRow item : items) {
            ObjectNode entry = array.addObject();
            entry.put("activity_item_id", item.id());
            entry.put("sku_id", item.skuId());
            entry.put("sale_price_cents", item.salePriceCents());
            entry.put("activity_stock", item.activityStock());
            entry.put("per_user_limit", item.perUserLimit());
            entry.put("allow_coupon", item.allowCoupon());
        }
        return node;
    }

    public ObjectNode couponTermsSnapshot(CouponRow coupon) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("coupon_id", coupon.id());
        node.put("name", coupon.name());
        node.put("coupon_type", coupon.couponType());
        node.put("threshold_cents", coupon.thresholdCents());
        node.put("discount_amount_cents", coupon.discountAmountCents());
        node.put("discount_rate_bps", coupon.discountRateBps());
        if (coupon.maxDiscountCents() == null) {
            node.putNull("max_discount_cents");
        } else {
            node.put("max_discount_cents", coupon.maxDiscountCents());
        }
        node.put("scope_type", coupon.scopeType());
        if (coupon.scopeIdsJson() == null) {
            node.putNull("scope_ids_json");
        } else {
            try {
                node.set("scope_ids_json", objectMapper.readTree(coupon.scopeIdsJson()));
            } catch (Exception ex) {
                node.putNull("scope_ids_json");
            }
        }
        node.put("total_quantity", coupon.totalQuantity());
        node.put("per_user_limit", coupon.perUserLimit());
        node.put("claim_start_at", coupon.claimStartAt().toString());
        node.put("claim_end_at", coupon.claimEndAt().toString());
        node.put("use_start_at", coupon.useStartAt().toString());
        node.put("use_end_at", coupon.useEndAt().toString());
        return node;
    }

    public boolean tryLockInventory(String storeId, String skuId, long quantity,
                                    String activityId, String operatorId, String source,
                                    LocalDateTime now) {
        int updated = jdbcTemplate.update(
                "UPDATE inventory SET locked = locked + ?, version = version + 1, updated_at = ? "
                        + "WHERE store_id = ? AND sku_id = ? AND on_hand - reserved - locked >= ?",
                quantity, ts(now), storeId, skuId, quantity);
        if (updated != 1) {
            return false;
        }
        InventoryState after = readInventory(storeId, skuId);
        InventoryState before = new InventoryState(after.onHand(), after.reserved(),
                after.locked() - quantity);
        insertInventoryLog(storeId, skuId, "FLASH_LOCK", 0L, 0L, quantity, before, after,
                "FLASH_SALE", activityId, operatorId, source, now);
        return true;
    }

    public boolean tryUnlockInventory(String storeId, String skuId, long quantity,
                                      String activityId, String operatorId, String source,
                                      LocalDateTime now) {
        if (quantity <= 0) {
            return true;
        }
        int updated = jdbcTemplate.update(
                "UPDATE inventory SET locked = locked - ?, version = version + 1, updated_at = ? "
                        + "WHERE store_id = ? AND sku_id = ? AND locked >= ?",
                quantity, ts(now), storeId, skuId, quantity);
        if (updated != 1) {
            return false;
        }
        InventoryState after = readInventory(storeId, skuId);
        InventoryState before = new InventoryState(after.onHand(), after.reserved(),
                after.locked() + quantity);
        insertInventoryLog(storeId, skuId, "FLASH_UNLOCK", 0L, 0L, -quantity, before, after,
                "FLASH_SALE", activityId, operatorId, source, now);
        return true;
    }

    public boolean convertLockedToReserved(String storeId, String skuId, long quantity,
                                           String orderId, String operatorId, String source,
                                           LocalDateTime now) {
        int updated = jdbcTemplate.update(
                "UPDATE inventory SET locked = locked - ?, reserved = reserved + ?, "
                        + "version = version + 1, updated_at = ? "
                        + "WHERE store_id = ? AND sku_id = ? AND locked >= ?",
                quantity, quantity, ts(now), storeId, skuId, quantity);
        if (updated != 1) {
            return false;
        }
        InventoryState after = readInventory(storeId, skuId);
        InventoryState before = new InventoryState(after.onHand(), after.reserved() - quantity,
                after.locked() + quantity);
        insertInventoryLog(storeId, skuId, "FLASH_TO_RESERVED", 0L, quantity, -quantity, before,
                after, "ORDER", orderId, operatorId, source, now);
        return true;
    }

    public boolean convertReservedToLocked(String storeId, String skuId, long quantity,
                                           String orderId, String operatorId, String source,
                                           LocalDateTime now) {
        int updated = jdbcTemplate.update(
                "UPDATE inventory SET reserved = reserved - ?, locked = locked + ?, "
                        + "version = version + 1, updated_at = ? "
                        + "WHERE store_id = ? AND sku_id = ? AND reserved >= ?",
                quantity, quantity, ts(now), storeId, skuId, quantity);
        if (updated != 1) {
            return false;
        }
        InventoryState after = readInventory(storeId, skuId);
        InventoryState before = new InventoryState(after.onHand(), after.reserved() + quantity,
                after.locked() - quantity);
        insertInventoryLog(storeId, skuId, "FLASH_RESERVED_TO_LOCKED", 0L, -quantity, quantity,
                before, after, "ORDER", orderId, operatorId, source, now);
        return true;
    }

    public boolean releaseFlashReserved(String storeId, String skuId, long quantity, String orderId,
                                        String operatorId, String source, LocalDateTime now) {
        int updated = jdbcTemplate.update(
                "UPDATE inventory SET reserved = reserved - ?, version = version + 1, updated_at = ? "
                        + "WHERE store_id = ? AND sku_id = ? AND reserved >= ?",
                quantity, ts(now), storeId, skuId, quantity);
        if (updated != 1) {
            return false;
        }
        InventoryState after = readInventory(storeId, skuId);
        InventoryState before = new InventoryState(after.onHand(), after.reserved() + quantity,
                after.locked());
        insertInventoryLog(storeId, skuId, "FLASH_RELEASE_RESERVED", 0L, -quantity, 0L, before,
                after, "ORDER", orderId, operatorId, source, now);
        return true;
    }

    private InventoryState readInventory(String storeId, String skuId) {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT on_hand, reserved, locked FROM inventory WHERE store_id = ? AND sku_id = ?",
                storeId, skuId);
        return new InventoryState(num(row.get("on_hand")), num(row.get("reserved")),
                num(row.get("locked")));
    }

    private void insertInventoryLog(String storeId, String skuId, String changeType,
                                    long deltaOnHand, long deltaReserved, long deltaLocked,
                                    InventoryState before, InventoryState after, String bizType,
                                    String bizId, String operatorId, String source,
                                    LocalDateTime now) {
        jdbcTemplate.update(
                "INSERT INTO inventory_logs (id, store_id, sku_id, change_type, delta_on_hand, "
                        + "delta_reserved, delta_locked, before_json, after_json, biz_type, biz_id, "
                        + "operator_id, source, trace_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?)",
                UuidV7.nextString(), storeId, skuId, changeType, deltaOnHand, deltaReserved,
                deltaLocked, toJson(before), toJson(after), bizType, bizId, operatorId, source,
                ts(now), ts(now));
    }

    private String toJson(InventoryState state) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("on_hand", state.onHand());
        map.put("reserved", state.reserved());
        map.put("locked", state.locked());
        try {
            return objectMapper.writeValueAsString(map);
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize inventory log");
        }
    }

    public static void require(boolean condition, ErrorCode code, String message) {
        if (!condition) {
            throw new ApiException(code, message);
        }
    }

    public static void requireField(boolean condition, String field, String message) {
        if (!condition) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, message, Map.of("field", field));
        }
    }

    public static String text(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        JsonNode value = node.get(field);
        if (!value.isTextual()) {
            return null;
        }
        String text = value.asText().trim();
        return text.isEmpty() ? null : text;
    }

    public static Long longValue(JsonNode node, String field) {
        if (node == null || !node.has(field) || !node.get(field).isIntegralNumber()) {
            return null;
        }
        return node.get(field).asLong();
    }

    public static LocalDateTime local(LocalDateTime value) {
        return value;
    }

    private static Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static long num(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }

    private record InventoryState(long onHand, long reserved, long locked) {
    }
}
