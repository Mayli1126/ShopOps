package com.shopops.promotion.service;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.order.repository.OrderRows.OrderItemRow;
import com.shopops.order.repository.OrderRows.OrderRow;
import com.shopops.promotion.repository.FlashSaleRepository;
import com.shopops.promotion.repository.PromotionRows.FlashActivityRow;
import com.shopops.promotion.repository.PromotionRows.FlashItemRow;
import com.shopops.promotion.repository.PromotionRows.FlashRecordRow;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** T18 integration hooks for FLASH_SALE orders: cancel/timeout release and payment PAID mark. */
@Component
public class FlashSaleOrderLifecycle {
    private final FlashSaleRepository repository;
    private final PromotionSupport promotionSupport;

    public FlashSaleOrderLifecycle(FlashSaleRepository repository,
                                   PromotionSupport promotionSupport) {
        this.repository = repository;
        this.promotionSupport = promotionSupport;
    }

    /** Normal cart order with active flash-sale item consumes locked activity stock. */
    public void reserveCartFlashLineInTx(String storeId, String orderId, String userId,
                                         String activityItemId, String skuId, int quantity,
                                         LocalDateTime now) {
        if (activityItemId == null || !com.shopops.common.support.OpsSupport.isUuid(activityItemId)) {
            throw new ApiException(ErrorCode.INVENTORY_INSUFFICIENT, "秒杀商品库存不足",
                    Map.of("sku_id", skuId));
        }
        FlashItemRow item = repository.findItemByIdForUpdate(activityItemId).orElse(null);
        if (item == null || !storeId.equals(item.storeId())) {
            throw new ApiException(ErrorCode.INVENTORY_INSUFFICIENT, "秒杀商品库存不足",
                    Map.of("sku_id", skuId));
        }
        if (repository.decrementRemainingStock(item.id(), quantity, now) != 1) {
            throw new ApiException(ErrorCode.INVENTORY_INSUFFICIENT, "秒杀商品库存不足",
                    Map.of("sku_id", skuId, "requested", quantity));
        }
        if (!promotionSupport.convertLockedToReserved(storeId, skuId, quantity, orderId, userId,
                PromotionSupport.SOURCE_FLASH_WORKER, now)) {
            throw new ApiException(ErrorCode.INVENTORY_INCONSISTENT, "秒杀锁定库存不一致",
                    Map.of("sku_id", skuId));
        }
    }

    /**
     * On pending FLASH_SALE order cancel/timeout: if activity not ENDED, reserved->locked and restore
     * activity remaining slot (FLASH_RESERVED_TO_LOCKED); if ENDED release reserved
     * (FLASH_RELEASE_RESERVED). Record ORDER_CREATED -> CANCELLED/EXPIRED. Caller owns transaction.
     */
    public void releaseOnCancelOrTimeoutInTx(OrderRow order, List<OrderItemRow> items,
                                             String recordStatus, String actorId, String source,
                                             LocalDateTime now) {
        for (OrderItemRow item : items) {
            if (item.flashSaleRecordId() == null) {
                if (item.activityId() != null && com.shopops.common.support.OpsSupport.isUuid(
                        item.activityId())) {
                    releaseCartFlashLineInTx(order, item, recordStatus, actorId, source, now);
                }
                continue;
            }
            FlashRecordRow pre = repository.findRecordById(item.flashSaleRecordId()).orElse(null);
            if (pre == null || !order.id().equals(pre.orderId())) {
                continue;
            }
            FlashActivityRow activity = repository.findActivityByIdForUpdate(pre.activityId())
                    .orElse(null);
            FlashRecordRow record = repository.findRecordByIdForUpdate(item.flashSaleRecordId())
                    .orElse(null);
            if (record == null || !order.id().equals(record.orderId())
                    || !"ORDER_CREATED".equals(record.status())) {
                continue;
            }
            FlashItemRow flashItem = repository.findItemByIdForUpdate(record.activityItemId())
                    .orElse(null);
            boolean ended = activity == null || "ENDED".equals(activity.status());
            if (!ended) {
                if (!promotionSupport.convertReservedToLocked(order.storeId(), item.skuId(),
                        record.quantity(), order.id(), actorId, source, now)) {
                    throw new ApiException(ErrorCode.INVENTORY_INCONSISTENT, "秒杀预占库存不一致",
                            Map.of("sku_id", item.skuId()));
                }
                if (flashItem != null) {
                    repository.restoreRemainingStock(flashItem.id(), record.quantity(), now);
                }
            } else {
                if (!promotionSupport.releaseFlashReserved(order.storeId(), item.skuId(),
                        record.quantity(), order.id(), actorId, source, now)) {
                    throw new ApiException(ErrorCode.INVENTORY_INCONSISTENT, "秒杀预占库存不一致",
                            Map.of("sku_id", item.skuId()));
                }
            }
            int updated = repository.updateRecordStatusOnly(record.id(), record.version(),
                    "ORDER_CREATED", recordStatus, now);
            if (updated != 1) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "秒杀记录状态并发冲突");
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("record_id", record.id());
            payload.put("status", recordStatus);
            payload.put("order_id", order.id());
            promotionSupport.emit("flash_sale.record.updated", order.storeId(),
                    "FLASH_SALE_RECORD", record.id(), record.version() + 1, payload);
            Map<String, Object> auditAfter = new LinkedHashMap<>();
            auditAfter.put("record_id", record.id());
            auditAfter.put("order_id", order.id());
            auditAfter.put("status", recordStatus);
            auditAfter.put("activity_ended", ended);
            auditAfter.put("slot_restored", !ended);
            promotionSupport.audit(order.storeId(), actorId, source, "FLASH_SALE_RECORD",
                    record.id(), "FLASH_SALE_RECORD_" + recordStatus, null, auditAfter);
        }
    }

    private void releaseCartFlashLineInTx(OrderRow order, OrderItemRow item, String recordStatus,
                                          String actorId, String source, LocalDateTime now) {
        FlashActivityRow activity = repository.findActivityByIdForUpdate(item.activityId())
                .orElse(null);
        FlashItemRow flashItem = repository.findItemByActivitySkuForUpdate(item.activityId(),
                item.skuId()).orElse(null);
        boolean ended = activity == null || "ENDED".equals(activity.status());
        if (!ended) {
            if (!promotionSupport.convertReservedToLocked(order.storeId(), item.skuId(),
                    item.quantity(), order.id(), actorId, source, now)) {
                throw new ApiException(ErrorCode.INVENTORY_INCONSISTENT, "秒杀预占库存不一致",
                        Map.of("sku_id", item.skuId()));
            }
            if (flashItem != null) {
                repository.restoreRemainingStock(flashItem.id(), item.quantity(), now);
            }
        } else if (!promotionSupport.releaseFlashReserved(order.storeId(), item.skuId(),
                item.quantity(), order.id(), actorId, source, now)) {
            throw new ApiException(ErrorCode.INVENTORY_INCONSISTENT, "秒杀预占库存不一致",
                    Map.of("sku_id", item.skuId()));
        }
        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("order_id", order.id());
        auditAfter.put("activity_id", item.activityId());
        auditAfter.put("sku_id", item.skuId());
        auditAfter.put("quantity", item.quantity());
        auditAfter.put("activity_ended", ended);
        auditAfter.put("slot_restored", !ended);
        promotionSupport.audit(order.storeId(), actorId, source, "ORDER", order.id(),
                "FLASH_SALE_CART_SLOT_RELEASED", null, auditAfter);
    }

    /** Payment success: ORDER_CREATED -> PAID. Idempotent. Caller owns transaction. */
    public void markPaidInTx(String storeId, String orderId, LocalDateTime now) {
        FlashRecordRow pre = repository.findRecordByOrderId(orderId).orElse(null);
        if (pre == null) {
            return;
        }
        FlashRecordRow record = repository.findRecordByIdForUpdate(pre.id()).orElse(null);
        if (record == null || !orderId.equals(record.orderId())
                || !"ORDER_CREATED".equals(record.status())) {
            return;
        }
        int updated = repository.updateRecordStatusOnly(record.id(), record.version(),
                "ORDER_CREATED", "PAID", now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "秒杀记录支付状态并发冲突");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("record_id", record.id());
        payload.put("status", "PAID");
        payload.put("order_id", orderId);
        promotionSupport.emit("flash_sale.record.updated", storeId, "FLASH_SALE_RECORD",
                record.id(), record.version() + 1, payload);
        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("record_id", record.id());
        auditAfter.put("order_id", orderId);
        auditAfter.put("status", "PAID");
        promotionSupport.audit(storeId, null, PromotionSupport.SOURCE_PAYMENT,
                "FLASH_SALE_RECORD", record.id(), "FLASH_SALE_RECORD_PAID", null, auditAfter);
    }
}
