package com.shopops.promotion.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.trace.TraceContextScope;
import com.shopops.order.dto.AddressSnapshot;
import com.shopops.order.repository.AddressRepository;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.AddressRow;
import com.shopops.order.repository.OrderRows.OrderItemRow;
import com.shopops.order.repository.OrderRows.OrderRow;
import com.shopops.order.service.OrderConfigService;
import com.shopops.promotion.repository.FlashSaleRepository;
import com.shopops.promotion.repository.PromotionRows.FlashActivityRow;
import com.shopops.promotion.repository.PromotionRows.FlashItemRow;
import com.shopops.promotion.repository.PromotionRows.FlashRecordRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** T18 asynchronous flash-sale order worker: PENDING_ORDER -> ORDER_CREATED / FAILED. */
@Component
public class FlashSaleOrderWorker {
    private static final Logger log = LoggerFactory.getLogger(FlashSaleOrderWorker.class);

    private final FlashSaleRepository repository;
    private final PromotionSupport promotionSupport;
    private final OrderRepository orderRepository;
    private final AddressRepository addressRepository;
    private final OrderConfigService orderConfigService;
    private final OutboxEventService outboxEventService;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final boolean enabled;
    private final int batchSize;

    public FlashSaleOrderWorker(FlashSaleRepository repository, PromotionSupport promotionSupport,
                                OrderRepository orderRepository, AddressRepository addressRepository,
                                OrderConfigService orderConfigService,
                                OutboxEventService outboxEventService, JdbcTemplate jdbcTemplate,
                                ObjectMapper objectMapper,
                                PlatformTransactionManager transactionManager,
                                @Value("${shopops.flash-sale.worker-enabled:true}") boolean enabled,
                                @Value("${shopops.flash-sale.worker-batch-size:100}") int batchSize) {
        this.repository = repository;
        this.promotionSupport = promotionSupport;
        this.orderRepository = orderRepository;
        this.addressRepository = addressRepository;
        this.orderConfigService = orderConfigService;
        this.outboxEventService = outboxEventService;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.enabled = enabled;
        this.batchSize = Math.max(1, batchSize);
    }

    @Scheduled(fixedDelayString = "${shopops.flash-sale.worker-interval-ms:500}")
    public void scheduledProcess() {
        if (!enabled) {
            return;
        }
        try (TraceContextScope ignored = TraceContextScope.ensure("worker-flash-order")) {
            try {
                processPending(batchSize);
            } catch (RuntimeException ex) {
                log.warn("Flash sale order worker scan failed: {}", ex.getClass().getSimpleName());
            }
        }
    }

    public int processPending(int limit) {
        try (TraceContextScope ignored = TraceContextScope.ensure("worker-flash-order")) {
            int processed = 0;
            List<FlashRecordRow> pending = repository.listPendingRecords(Math.max(1, limit));
            for (FlashRecordRow record : pending) {
                try {
                    if (processOne(record.id())) {
                        processed++;
                    }
                } catch (WorkerFailure failure) {
                    try {
                        markFailed(record.id(), failure.getMessage());
                    } catch (RuntimeException ex) {
                        log.warn("Flash sale worker failure writeback failed for record {}",
                                record.id());
                    }
                } catch (RuntimeException ex) {
                    log.warn("Flash sale worker transient error for record {}: {}",
                            record.id(), ex.getClass().getSimpleName());
                }
            }
            return processed;
        }
    }

    private boolean processOne(String recordId) {
        Boolean result = transactionTemplate.execute(tx -> processInTx(recordId));
        return Boolean.TRUE.equals(result);
    }

    private boolean processInTx(String recordId) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        FlashRecordRow record = repository.findRecordByIdForUpdate(recordId).orElse(null);
        if (record == null || !"PENDING_ORDER".equals(record.status())) {
            return false;
        }
        FlashActivityRow activity = repository.findActivityById(record.activityId())
                .orElseThrow(() -> new WorkerFailure("ACTIVITY_NOT_FOUND"));
        FlashItemRow item = repository.findItemById(record.activityItemId())
                .orElseThrow(() -> new WorkerFailure("ACTIVITY_ITEM_NOT_FOUND"));
        List<AddressRow> addresses = addressRepository.listActiveByUser(record.userId(), 1, 0);
        if (addresses.isEmpty()) {
            throw new WorkerFailure("NO_ADDRESS");
        }
        AddressRow address = addresses.get(0);
        SkuRow sku = loadSku(record.storeId(), item.skuId(), record.activityItemId());
        OrderConfigService.OrderConfig config = orderConfigService.load(record.storeId());
        String orderId = UuidV7.nextString();
        if (!promotionSupport.convertLockedToReserved(record.storeId(), item.skuId(),
                record.quantity(), orderId, record.userId(), PromotionSupport.SOURCE_FLASH_WORKER,
                now)) {
            throw new WorkerFailure("FLASH_LOCK_INCONSISTENT");
        }
        AddressSnapshot snapshot = new AddressSnapshot(address.recipient(), address.phone(),
                address.province(), address.city(), address.district(), address.detail());
        String shippingJson = toJson(snapshot);
        long lineAmount = Math.multiplyExact(item.salePriceCents(), (long) record.quantity());
        LocalDateTime deadline = now.plusMinutes(config.paymentTimeoutMinutes());
        OrderRow order = new OrderRow(orderId, record.storeId(), record.userId(), "FLASH_SALE",
                "PENDING_PAYMENT", "NONE", lineAmount, 0L, 0L, lineAmount, 0L, null, 0L,
                shippingJson, deadline, null, null, null, null, null, null, 0L, now, now);
        orderRepository.insertOrder(order);
        OrderItemRow orderItem = new OrderItemRow(UuidV7.nextString(), orderId, record.storeId(),
                sku.productId(), item.skuId(), sku.productTitle(), sku.specJson(),
                item.salePriceCents(), record.quantity(), lineAmount, 0L, lineAmount,
                record.activityId(), record.id());
        orderRepository.insertOrderItems(List.of(orderItem));
        int recordUpdated = repository.updateRecordStatus(record.id(), record.version(),
                "PENDING_ORDER", "ORDER_CREATED", orderId, now);
        if (recordUpdated != 1) {
            throw new IllegalStateException("flash_sale_record_status_conflict");
        }
        Map<String, Object> orderPayload = new LinkedHashMap<>();
        orderPayload.put("order_id", orderId);
        orderPayload.put("user_id", record.userId());
        orderPayload.put("order_source", "FLASH_SALE");
        orderPayload.put("payable_cents", lineAmount);
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "order.created",
                record.storeId(), "ORDER", orderId, 0L, orderPayload, null));
        Map<String, Object> recordPayload = new LinkedHashMap<>();
        recordPayload.put("record_id", record.id());
        recordPayload.put("status", "ORDER_CREATED");
        recordPayload.put("order_id", orderId);
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "flash_sale.record.updated", record.storeId(), "FLASH_SALE_RECORD", record.id(),
                record.version() + 1, recordPayload, null));
        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("order_id", orderId);
        auditAfter.put("order_source", "FLASH_SALE");
        auditAfter.put("status", "PENDING_PAYMENT");
        auditAfter.put("payable_cents", lineAmount);
        auditAfter.put("flash_sale_record_id", record.id());
        auditAfter.put("activity_id", record.activityId());
        auditAfter.put("payment_deadline_at", deadline.toString());
        promotionSupport.audit(record.storeId(), record.userId(),
                PromotionSupport.SOURCE_FLASH_WORKER, "ORDER", orderId, "ORDER_CREATED", null,
                auditAfter);
        return true;
    }

    private void markFailed(String recordId, String reason) {
        transactionTemplate.executeWithoutResult(tx -> {
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            FlashRecordRow record = repository.findRecordByIdForUpdate(recordId).orElse(null);
            if (record == null || !"PENDING_ORDER".equals(record.status())) {
                return;
            }
            FlashActivityRow activity = repository.findActivityById(record.activityId())
                    .orElse(null);
            FlashItemRow item = repository.findItemById(record.activityItemId()).orElse(null);
            if (activity != null && item != null) {
                if ("ENDED".equals(activity.status())) {
                    promotionSupport.tryUnlockInventory(record.storeId(), item.skuId(),
                            record.quantity(), record.activityId(), null,
                            PromotionSupport.SOURCE_FLASH_WORKER, now);
                } else {
                    repository.restoreRemainingStock(item.id(), record.quantity(), now);
                }
            }
            int updated = repository.updateRecordStatusOnly(record.id(), record.version(),
                    "PENDING_ORDER", "FAILED", now);
            if (updated != 1) {
                return;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("record_id", record.id());
            payload.put("status", "FAILED");
            payload.put("order_id", null);
            promotionSupport.emit("flash_sale.record.updated", record.storeId(),
                    "FLASH_SALE_RECORD", record.id(), record.version() + 1, payload);
            Map<String, Object> auditAfter = new LinkedHashMap<>();
            auditAfter.put("record_id", record.id());
            auditAfter.put("status", "FAILED");
            auditAfter.put("reason", OpsSupport.truncate(reason, 128));
            promotionSupport.audit(record.storeId(), null,
                    PromotionSupport.SOURCE_FLASH_WORKER, "FLASH_SALE_RECORD", record.id(),
                    "FLASH_SALE_ORDER_FAILED", null, auditAfter);
        });
    }

    private SkuRow loadSku(String storeId, String skuId, String activityItemId) {
        List<SkuRow> rows = jdbcTemplate.query(
                "SELECT s.product_id, s.spec_json, p.title FROM product_skus s "
                        + "LEFT JOIN products p ON p.id = s.product_id "
                        + "WHERE s.id = ? AND s.store_id = ?",
                (rs, rowNum) -> new SkuRow(rs.getString("product_id"),
                        rs.getString("title") == null ? "秒杀商品" : rs.getString("title"),
                        rs.getString("spec_json")),
                skuId, storeId);
        if (rows.isEmpty()) {
            throw new WorkerFailure("SKU_NOT_FOUND");
        }
        SkuRow row = rows.get(0);
        if (row.productId() == null) {
            throw new WorkerFailure("PRODUCT_NOT_FOUND");
        }
        return row;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new WorkerFailure("SERIALIZATION_FAILED");
        }
    }

    private static final class WorkerFailure extends RuntimeException {
        WorkerFailure(String message) {
            super(message);
        }
    }

    private record SkuRow(String productId, String productTitle, String specJson) {
    }
}
