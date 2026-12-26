package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.order.service.OrderTimeoutService;
import com.shopops.promotion.service.FlashSaleService;
import com.shopops.support.Batch2TestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestPropertySource(properties = "shopops.test.mock-action-handlers=false")
class FlashSaleIT extends Batch2TestBase {

    @Autowired
    private FlashSaleService flashSaleService;

    @Autowired
    private OrderTimeoutService orderTimeoutService;

    @AfterEach
    void cleanPromotionFixture() {
        for (String storeId : new ArrayList<>(createdStoreIds)) {
            jdbcTemplate.update("DELETE FROM flash_sale_records WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM flash_sale_items WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM flash_sale_activities WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store_configs WHERE store_id = ?", storeId);
        }
        jdbcTemplate.update("DELETE FROM reset_batches");
    }

    @Test
    void publishApprovalLocksInventoryIncreaseAndEndReleases() {
        TestUser admin = newDirectUser("fs_admin", "管理员");
        String store = newStore(admin, "Flash Publish Store");
        TestUser ops = newMember(store, "fs_ops", "OPS", "运营");
        TestUser approver = newMember(store, "fs_appr", "APPROVER", "审批");
        TestUser cs = newMember(store, "fs_cs", "CS", "客服");
        String category = newCategory("flash-pub");
        SkuFixture sku = createOnlineSku(store, category, "秒杀发布商品", 10000, 100);

        Map<String, Object> body = flashBody("早鸟秒杀", Instant.now().plusSeconds(3600),
                Instant.now().plusSeconds(7200), sku.skuId(), 8000, 5, 2, false);
        ResponseEntity<JsonNode> created = opsPost(store, ops, "/api/ops/flash-sales", body);
        assertEquals(201, created.getStatusCode().value(), String.valueOf(created.getBody()));
        String activityId = created.getBody().path("data").path("id").asText();
        String itemId = created.getBody().path("data").path("items").get(0).path("id").asText();
        assertEquals("DRAFT", created.getBody().path("data").path("status").asText());
        assertEquals(5, created.getBody().path("data").path("items").get(0).path("remaining_stock").asInt());
        assertEquals(403, opsPost(store, cs, "/api/ops/flash-sales", body).getStatusCode().value());

        ResponseEntity<JsonNode> proposal = propose(store, ops, "fs-pub-key-" + UuidV7.nextString(),
                "PUBLISH_FLASH_SALE", "APPROVAL", Map.of("activity_id", activityId), "发布秒杀", null);
        assertEquals(202, proposal.getStatusCode().value(), String.valueOf(proposal.getBody()));
        String approvalId = proposal.getBody().path("data").path("approval_id").asText();
        assertEquals("PENDING_REVIEW", activityStatus(activityId));
        ResponseEntity<JsonNode> approved = approve(store, approver, approvalId,
                "fs-appr-key-" + UuidV7.nextString(), "同意发布");
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("EXECUTED", approved.getBody().path("data").path("status").asText());
        assertEquals("SCHEDULED", activityStatus(activityId));
        assertEquals(5L, lockedStock(store, sku.skuId()));
        assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND sku_id = ? AND change_type = 'FLASH_LOCK'", store, sku.skuId()));
        assertTrue(countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'flash_sale.activity.changed'", store) >= 2);

        ResponseEntity<JsonNode> increase = propose(store, ops,
                "fs-inc-key-" + UuidV7.nextString(), "INCREASE_FLASH_SALE_STOCK", "APPROVAL",
                Map.of("activity_id", activityId,
                        "items", List.of(Map.of("activity_item_id", itemId, "delta", 2))),
                "增加库存", null);
        assertEquals(202, increase.getStatusCode().value(), String.valueOf(increase.getBody()));
        String incApproval = increase.getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> incApproved = approve(store, approver,
                incApproval, "fs-inc-appr-" + UuidV7.nextString(), "同意加库存");
        assertEquals(200, incApproved.getStatusCode().value(), String.valueOf(incApproved.getBody()));
        assertEquals(7L, lockedStock(store, sku.skuId()));
        assertEquals(7, countRows("SELECT activity_stock FROM flash_sale_items WHERE id = ?", itemId));
        assertEquals(7, countRows("SELECT remaining_stock FROM flash_sale_items WHERE id = ?", itemId));

        HttpHeaders endHeaders = opsHeaders(ops, store);
        endHeaders.set("Idempotency-Key", "fs-end-key-" + UuidV7.nextString());
        ResponseEntity<JsonNode> ended = TestHttpSupport.post(restTemplate,
                url("/api/ops/flash-sales/" + activityId + "/end"), null, endHeaders);
        assertEquals(200, ended.getStatusCode().value(), String.valueOf(ended.getBody()));
        assertEquals("ENDED", ended.getBody().path("data").path("status").asText());
        assertEquals(0L, lockedStock(store, sku.skuId()));
        assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND sku_id = ? AND change_type = 'FLASH_UNLOCK'", store, sku.skuId()));
        assertEquals(0, countRows("SELECT remaining_stock FROM flash_sale_items WHERE id = ?", itemId));

        TestUser otherAdmin = newDirectUser("fs_other", "其他管理员");
        String otherStore = newStore(otherAdmin, "Other Flash Store");
        assertEquals(403, opsGet(otherStore, otherAdmin, "/api/ops/flash-sales/" + activityId)
                .getStatusCode().value());
    }

    @Test
    void grabConcurrencyLimitWorkerPaymentCancelTimeoutAndSameKeyRetry() throws Exception {
        TestUser admin = newDirectUser("fsg_admin", "管理员");
        String store = newStore(admin, "Flash Grab Store");
        TestUser ops = newMember(store, "fsg_ops", "OPS", "运营");
        TestUser approver = newMember(store, "fsg_appr", "APPROVER", "审批");
        String category = newCategory("flash-grab");
        SkuFixture sku = createOnlineSku(store, category, "抢购商品", 1000, 100);
        setOrderConfigDirect(store, 30, 0, 0);

        // Same-key failed retry: ACTIVITY_NOT_STARTED then activate and retry same key/body.
        TestUser retryUser = newDirectUser("fsg_retry", "重试用户");
        insertAddressDirect(retryUser.id(), "重试用户", "13800138000", "重试地址");
        String retryActivity = createPublishedActivity(store, ops, approver, sku.skuId(),
                "重试活动", "1000", 1, 1, true, false);
        String retryItem = jdbcTemplate.queryForObject(
                "SELECT id FROM flash_sale_items WHERE activity_id = ?", String.class, retryActivity);
        String sameKey = "fs-same-key-" + UuidV7.nextString();
        ResponseEntity<JsonNode> early = mallPost(retryUser, "/api/mall/flash-sales/"
                + retryActivity + "/items/" + retryItem + "/grab", Map.of("quantity", 1), sameKey);
        assertEquals(409, early.getStatusCode().value(), String.valueOf(early.getBody()));
        assertEquals("ACTIVITY_NOT_STARTED", early.getBody().path("code").asText());
        jdbcTemplate.update("UPDATE flash_sale_activities SET start_at = ?, end_at = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1)),
                Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).plusHours(1)), retryActivity);
        flashSaleService.syncStore(store, LocalDateTime.now(ZoneOffset.UTC));
        ResponseEntity<JsonNode> retried = mallPost(retryUser, "/api/mall/flash-sales/"
                + retryActivity + "/items/" + retryItem + "/grab", Map.of("quantity", 1), sameKey);
        assertEquals(202, retried.getStatusCode().value(), String.valueOf(retried.getBody()));
        String retryRecordId = retried.getBody().path("data").path("id").asText();
        ResponseEntity<JsonNode> replay = mallPost(retryUser, "/api/mall/flash-sales/"
                + retryActivity + "/items/" + retryItem + "/grab", Map.of("quantity", 1), sameKey);
        assertEquals(202, replay.getStatusCode().value(), String.valueOf(replay.getBody()));
        assertEquals(retryRecordId, replay.getBody().path("data").path("id").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM flash_sale_records WHERE activity_item_id = ?",
                retryItem));
        ResponseEntity<JsonNode> record = getAuth("/api/mall/flash-sales/records/" + retryRecordId,
                retryUser);
        assertEquals(200, record.getStatusCode().value(), String.valueOf(record.getBody()));
        assertEquals(retryRecordId, record.getBody().path("data").path("id").asText());

        // Main activity: stock 3, per-user limit 2.
        String activityId = createPublishedActivity(store, ops, approver, sku.skuId(),
                "并发抢购", "700", 3, 2, false, true);
        String itemId = jdbcTemplate.queryForObject(
                "SELECT id FROM flash_sale_items WHERE activity_id = ?", String.class, activityId);
        TestUser buyer1 = newDirectUser("fsg_b1", "买家一");
        TestUser buyer2 = newDirectUser("fsg_b2", "买家二");
        TestUser buyer3 = newDirectUser("fsg_b3", "买家三");
        insertAddressDirect(buyer1.id(), "买家一", "13800138001", "地址一");
        insertAddressDirect(buyer2.id(), "买家二", "13800138002", "地址二");
        insertAddressDirect(buyer3.id(), "买家三", "13800138003", "地址三");

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit((Callable<ResponseEntity<JsonNode>>) () -> {
                ready.countDown();
                go.await();
                return mallPost(buyer1, "/api/mall/flash-sales/" + activityId + "/items/" + itemId
                        + "/grab", Map.of("quantity", 1), "fs-conc-" + UuidV7.nextString());
            }));
        }
        ready.await();
        go.countDown();
        int success = 0;
        int limitRejected = 0;
        for (Future<ResponseEntity<JsonNode>> future : futures) {
            ResponseEntity<JsonNode> response = future.get();
            if (response.getStatusCode().value() == 202) {
                success++;
            } else if (response.getStatusCode().value() == 409
                    && "PURCHASE_LIMIT_EXCEEDED".equals(response.getBody().path("code").asText())) {
                limitRejected++;
            }
        }
        pool.shutdownNow();
        assertEquals(2, success);
        assertEquals(threads - 2, limitRejected);
        assertEquals(1, countRows("SELECT remaining_stock FROM flash_sale_items WHERE id = ?", itemId));

        ResponseEntity<JsonNode> buyer2Grab = mallPost(buyer2, "/api/mall/flash-sales/" + activityId
                + "/items/" + itemId + "/grab", Map.of("quantity", 1), "fs-b2-key-" + UuidV7.nextString());
        assertEquals(202, buyer2Grab.getStatusCode().value(), String.valueOf(buyer2Grab.getBody()));
        assertEquals(0, countRows("SELECT remaining_stock FROM flash_sale_items WHERE id = ?", itemId));
        assertFalse(jdbcTemplate.queryForObject(
                "SELECT sold_out_at FROM flash_sale_items WHERE id = ?", Timestamp.class, itemId) == null);
        ResponseEntity<JsonNode> buyer3Grab = mallPost(buyer3, "/api/mall/flash-sales/" + activityId
                + "/items/" + itemId + "/grab", Map.of("quantity", 1), "fs-b3-key-" + UuidV7.nextString());
        assertEquals(409, buyer3Grab.getStatusCode().value());
        assertEquals("ACTIVITY_SOLD_OUT", buyer3Grab.getBody().path("code").asText());

        // Wait async worker creates 3 FLASH_SALE orders.
        waitUntil(() -> countRows("SELECT COUNT(*) FROM flash_sale_records WHERE activity_id = ? "
                + "AND status = 'ORDER_CREATED'", activityId) == 3, 5000);
        assertEquals(3, countRows("SELECT COUNT(DISTINCT oi.order_id) FROM order_items oi "
                + "JOIN orders o ON o.id = oi.order_id WHERE o.store_id = ? "
                + "AND o.order_source = 'FLASH_SALE' AND oi.activity_id = ?", store, activityId));
        List<Map<String, Object>> records = jdbcTemplate.queryForList(
                "SELECT id, order_id, user_id, status FROM flash_sale_records WHERE activity_id = ? "
                        + "ORDER BY created_at ASC, id ASC", activityId);
        String order1 = String.valueOf(records.get(0).get("order_id"));
        String record1 = String.valueOf(records.get(0).get("id"));
        String order2 = String.valueOf(records.get(1).get("order_id"));
        String record2 = String.valueOf(records.get(1).get("id"));
        assertEquals("ORDER_CREATED", String.valueOf(records.get(0).get("status")));
        assertTrue(countRows("SELECT COUNT(*) FROM order_items WHERE order_id = ? AND activity_id = ? "
                + "AND flash_sale_record_id = ?", order1, activityId, record1) == 1);

        // Cancel first pending flash order: record CANCELLED, slot restored (remaining 0->1), reserved->locked.
        String buyer1Order = null;
        String buyer1Record = null;
        String buyer2Order = null;
        String buyer2Record = null;
        for (Map<String, Object> r : records) {
            if (buyer1.id().equals(String.valueOf(r.get("user_id")))) {
                if (buyer1Order == null) {
                    buyer1Order = String.valueOf(r.get("order_id"));
                    buyer1Record = String.valueOf(r.get("id"));
                }
            } else if (buyer2.id().equals(String.valueOf(r.get("user_id")))) {
                buyer2Order = String.valueOf(r.get("order_id"));
                buyer2Record = String.valueOf(r.get("id"));
            }
        }
        assertNotNull(buyer1Order);
        assertNotNull(buyer2Order);
        ResponseEntity<JsonNode> cancelled = mallPost(buyer1, "/api/mall/orders/" + buyer1Order
                + "/cancel", Map.of("reason", "不想要了"), "fs-cancel-key-" + UuidV7.nextString());
        assertEquals(200, cancelled.getStatusCode().value(), String.valueOf(cancelled.getBody()));
        assertEquals("CANCELLED", recordStatus(buyer1Record));
        assertEquals(1, countRows("SELECT remaining_stock FROM flash_sale_items WHERE id = ?", itemId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND change_type = 'FLASH_RESERVED_TO_LOCKED' AND biz_id = ?", store, buyer1Order));

        // Pay buyer2 order via mock payment trigger: record PAID, no slot release.
        TestUser buyer2User = buyer2;
        ResponseEntity<JsonNode> pay = mallPost(buyer2User, "/api/mall/orders/" + buyer2Order + "/pay",
                Map.of(), "fs-pay-key-" + UuidV7.nextString());
        assertEquals(200, pay.getStatusCode().value(), String.valueOf(pay.getBody()));
        ResponseEntity<JsonNode> paid = mallPost(buyer2User, "/api/mall/orders/" + buyer2Order
                + "/pay/mock-callback", Map.of("outcome", "SUCCESS"), "fs-mock-key-" + UuidV7.nextString());
        assertEquals(200, paid.getStatusCode().value(), String.valueOf(paid.getBody()));
        assertEquals("PAID", recordStatus(buyer2Record));
        assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE' AND biz_id = ?", store, buyer2Order));
        assertEquals(1, countRows("SELECT remaining_stock FROM flash_sale_items WHERE id = ?", itemId));

        // Manual end releases remaining restored slot and any locked pending units invariant.
        HttpHeaders endHeaders = opsHeaders(ops, store);
        endHeaders.set("Idempotency-Key", "fs-end-key-" + UuidV7.nextString());
        ResponseEntity<JsonNode> ended = TestHttpSupport.post(restTemplate,
                url("/api/ops/flash-sales/" + activityId + "/end"), null, endHeaders);
        assertEquals(200, ended.getStatusCode().value(), String.valueOf(ended.getBody()));
        assertEquals("ENDED", activityStatus(activityId));
        assertEquals(0L, lockedStock(store, sku.skuId()));
        assertTrue(countRows("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND sku_id = ? AND change_type = 'FLASH_UNLOCK'", store, sku.skuId()) >= 1);
        assertInventoryNonNegative(sku.skuId());
        // record ownership / privacy
        ResponseEntity<JsonNode> foreign = getAuth("/api/mall/flash-sales/records/" + buyer2Record,
                buyer1);
        assertEquals(404, foreign.getStatusCode().value());
    }

    @Test
    void timeoutReleasesFlashSlotAndLimit() {
        TestUser admin = newDirectUser("fst_admin", "管理员");
        String store = newStore(admin, "Flash Timeout Store");
        TestUser ops = newMember(store, "fst_ops", "OPS", "运营");
        TestUser approver = newMember(store, "fst_appr", "APPROVER", "审批");
        String category = newCategory("flash-timeout");
        SkuFixture sku = createOnlineSku(store, category, "超时商品", 1000, 50);
        setOrderConfigDirect(store, 30, 0, 0);
        String activityId = createPublishedActivity(store, ops, approver, sku.skuId(),
                "超时活动", "500", 1, 1, false, true);
        String itemId = jdbcTemplate.queryForObject(
                "SELECT id FROM flash_sale_items WHERE activity_id = ?", String.class, activityId);
        TestUser buyer = newDirectUser("fst_buyer", "超时买家");
        insertAddressDirect(buyer.id(), "超时买家", "13800138004", "超时地址");
        ResponseEntity<JsonNode> grab = mallPost(buyer, "/api/mall/flash-sales/" + activityId
                + "/items/" + itemId + "/grab", Map.of("quantity", 1), "fst-grab-" + UuidV7.nextString());
        assertEquals(202, grab.getStatusCode().value(), String.valueOf(grab.getBody()));
        String recordId = grab.getBody().path("data").path("id").asText();
        waitUntil(() -> "ORDER_CREATED".equals(recordStatus(recordId)), 5000);
        String orderId = jdbcTemplate.queryForObject(
                "SELECT order_id FROM flash_sale_records WHERE id = ?", String.class, recordId);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update("UPDATE orders SET payment_deadline_at = ? WHERE id = ?",
                Timestamp.valueOf(now.minusMinutes(1)), orderId);
        assertTrue(orderTimeoutService.scanExpiredOrders(now) >= 1);
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, orderId));
        assertEquals("EXPIRED", recordStatus(recordId));
        assertEquals(1, countRows("SELECT remaining_stock FROM flash_sale_items WHERE id = ?", itemId));
        assertEquals(1L, lockedStock(store, sku.skuId()));
        assertInventoryNonNegative(sku.skuId());
        // Repeat timeout scan is idempotent/no negative inventory.
        orderTimeoutService.scanExpiredOrders(now.plusMinutes(1));
        assertEquals(1, countRows("SELECT remaining_stock FROM flash_sale_items WHERE id = ?", itemId));
        assertInventoryNonNegative(sku.skuId());
    }


    @Test
    void cartCheckoutConsumesFlashActivityStockAndRestoresOnCancel() {
        TestUser admin = newDirectUser("fscc_admin", "管理员");
        String store = newStore(admin, "Flash Cart Store");
        TestUser ops = newMember(store, "fscc_ops", "OPS", "运营");
        TestUser approver = newMember(store, "fscc_appr", "APPROVER", "审批");
        String category = newCategory("flash-cart");
        SkuFixture sku = createOnlineSku(store, category, "秒杀购物车商品", 1000, 5);
        setOrderConfigDirect(store, 30, 0, 0);
        String activityId = createPublishedActivity(store, ops, approver, sku.skuId(),
                "购物车秒杀", "600", 5, 2, false, true);
        TestUser buyer = newDirectUser("fscc_buyer", "买家");
        String addressId = insertAddressDirectReturnId(buyer.id());
        String cartItemId = addCartItemDirect(buyer.id(), store, sku.skuId(), 1);
        ResponseEntity<JsonNode> preview = mallPost(buyer, "/api/mall/checkout/preview",
                TestHttpSupport.map("store_id", store, "address_id", addressId,
                        "cart_item_ids", List.of(cartItemId)), null);
        assertEquals(200, preview.getStatusCode().value(), String.valueOf(preview.getBody()));
        assertEquals(600, preview.getBody().path("data").path("items").get(0).path("unit_price_cents").asLong());
        ResponseEntity<JsonNode> orderResp = mallPost(buyer, "/api/mall/orders",
                TestHttpSupport.map("store_id", store, "address_id", addressId,
                        "cart_item_ids", List.of(cartItemId)), "fscc-order-" + UuidV7.nextString());
        assertEquals(201, orderResp.getStatusCode().value(), String.valueOf(orderResp.getBody()));
        JsonNode order = orderResp.getBody().path("data");
        assertEquals("FLASH_SALE", order.path("order_source").asText());
        assertEquals(activityId, order.path("items").get(0).path("activity_id").asText());
        assertEquals(600, order.path("payable_cents").asLong());
        Map<String, Object> inv = jdbcTemplate.queryForMap(
                "SELECT reserved, locked FROM inventory WHERE store_id = ? AND sku_id = ?",
                store, sku.skuId());
        assertEquals(1L, ((Number) inv.get("reserved")).longValue());
        assertEquals(4L, ((Number) inv.get("locked")).longValue());
        assertEquals(4, countRows("SELECT remaining_stock FROM flash_sale_items WHERE activity_id = ?",
                activityId));
        ResponseEntity<JsonNode> cancelled = mallPost(buyer,
                "/api/mall/orders/" + order.path("id").asText() + "/cancel",
                Map.of("reason", "取消"), "fscc-cancel-" + UuidV7.nextString());
        assertEquals(200, cancelled.getStatusCode().value(), String.valueOf(cancelled.getBody()));
        Map<String, Object> invAfter = jdbcTemplate.queryForMap(
                "SELECT reserved, locked FROM inventory WHERE store_id = ? AND sku_id = ?",
                store, sku.skuId());
        assertEquals(0L, ((Number) invAfter.get("reserved")).longValue());
        assertEquals(5L, ((Number) invAfter.get("locked")).longValue());
        assertEquals(5, countRows("SELECT remaining_stock FROM flash_sale_items WHERE activity_id = ?",
                activityId));
    }

    private String insertAddressDirectReturnId(String userId) {
        String id = UuidV7.nextString();
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC));
        jdbcTemplate.update("INSERT INTO user_addresses (id, user_id, recipient, phone, province, "
                        + "city, district, detail, is_default, created_at, updated_at) "
                        + "VALUES (?, ?, '收件人', '13800138000', '省', '市', '区', '地址', TRUE, ?, ?)",
                id, userId, now, now);
        return id;
    }

    private String addCartItemDirect(String userId, String storeId, String skuId, int quantity) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC));
        String cartId = jdbcTemplate.query(
                        "SELECT id FROM carts WHERE user_id = ? AND store_id = ?",
                        (rs, rowNum) -> rs.getString("id"), userId, storeId)
                .stream().findFirst().orElse(null);
        if (cartId == null) {
            cartId = UuidV7.nextString();
            jdbcTemplate.update("INSERT INTO carts (id, store_id, user_id, created_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?)", cartId, storeId, userId, now, now);
        }
        String itemId = UuidV7.nextString();
        jdbcTemplate.update("INSERT INTO cart_items (id, cart_id, store_id, sku_id, quantity, "
                        + "selected, created_at, updated_at) VALUES (?, ?, ?, ?, ?, TRUE, ?, ?)",
                itemId, cartId, storeId, skuId, quantity, now, now);
        return itemId;
    }

    private String createPublishedActivity(String store, TestUser ops, TestUser approver, String skuId,
                                           String name, String salePrice, int stock, int limit,
                                           boolean allowCoupon, boolean activeNow) {
        ResponseEntity<JsonNode> created = opsPost(store, ops, "/api/ops/flash-sales",
                flashBody(name, Instant.now().plusSeconds(3600), Instant.now().plusSeconds(7200),
                        skuId, Long.parseLong(salePrice), stock, limit, allowCoupon));
        assertEquals(201, created.getStatusCode().value(), String.valueOf(created.getBody()));
        String activityId = created.getBody().path("data").path("id").asText();
        ResponseEntity<JsonNode> proposal = propose(store, ops, "fs-create-key-" + UuidV7.nextString(),
                "PUBLISH_FLASH_SALE", "APPROVAL", Map.of("activity_id", activityId), "发布秒杀", null);
        assertEquals(202, proposal.getStatusCode().value(), String.valueOf(proposal.getBody()));
        String approvalId = proposal.getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> approved = approve(store, approver, approvalId,
                "fs-create-appr-" + UuidV7.nextString(), "同意");
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("EXECUTED", approved.getBody().path("data").path("status").asText());
        if (activeNow) {
            jdbcTemplate.update("UPDATE flash_sale_activities SET start_at = ?, end_at = ? WHERE id = ?",
                    Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1)),
                    Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).plusHours(1)), activityId);
            flashSaleService.syncStore(store, LocalDateTime.now(ZoneOffset.UTC));
            assertEquals("ACTIVE", activityStatus(activityId));
        }
        return activityId;
    }

    private Map<String, Object> flashBody(String name, Instant startAt, Instant endAt, String skuId,
                                          long salePrice, int stock, int limit, boolean allowCoupon) {
        return TestHttpSupport.map("name", name, "start_at", startAt.toString(),
                "end_at", endAt.toString(), "items", List.of(TestHttpSupport.map(
                        "sku_id", skuId, "sale_price_cents", salePrice,
                        "activity_stock", stock, "per_user_limit", limit,
                        "allow_coupon", allowCoupon)));
    }

    private SkuFixture createOnlineSku(String storeId, String categoryId, String title,
                                       long priceCents, long onHand) {
        String productId = UuidV7.nextString();
        String skuId = UuidV7.nextString();
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC));
        jdbcTemplate.update("INSERT INTO products (id, store_id, spu_code, category_id, title, "
                        + "brand, description, selling_points_json, images_json, status, "
                        + "current_version_no, compliance_status, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, 'Test', 'desc', '[\"p\"]', '[\"https://e.com/p.jpg\"]', "
                        + "'ONLINE', 1, 'PASS', 0, ?, ?)",
                productId, storeId, "SPU-" + productId, categoryId, title, now, now);
        jdbcTemplate.update("INSERT INTO product_skus (id, store_id, product_id, sku_code, spec_json, "
                        + "price_cents, cost_cents, status, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, '{\"color\":\"default\"}', ?, ?, 'ACTIVE', 0, ?, ?)",
                skuId, storeId, productId, "SKU-" + skuId, priceCents, Math.max(1, priceCents / 2),
                now, now);
        jdbcTemplate.update("INSERT INTO inventory (id, store_id, sku_id, on_hand, reserved, locked, "
                        + "version, created_at, updated_at) VALUES (?, ?, ?, ?, 0, 0, 0, ?, ?)",
                UuidV7.nextString(), storeId, skuId, onHand, now, now);
        return new SkuFixture(productId, skuId);
    }

    private void setOrderConfigDirect(String storeId, int timeout, int freight, int threshold) {
        String json = "{\"payment_timeout_minutes\":" + timeout + ",\"freight_flat_cents\":"
                + freight + ",\"free_shipping_threshold_cents\":" + threshold
                + ",\"payment_callback_window_minutes\":5,\"payment_pending_stuck_hours\":24}";
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC));
        jdbcTemplate.update("INSERT INTO store_configs (id, store_id, config_type, config_json, "
                        + "version, updated_by, created_at, updated_at) VALUES (?, ?, 'ORDER', ?, 0, "
                        + "NULL, ?, ?) ON DUPLICATE KEY UPDATE config_json = VALUES(config_json), "
                        + "updated_at = VALUES(updated_at)",
                UuidV7.nextString(), storeId, json, now, now);
    }

    private void insertAddressDirect(String userId, String recipient, String phone, String detail) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC));
        jdbcTemplate.update("INSERT INTO user_addresses (id, user_id, recipient, phone, province, "
                        + "city, district, detail, is_default, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, '省', '市', '区', ?, TRUE, ?, ?)",
                UuidV7.nextString(), userId, recipient, phone, detail, now, now);
    }

    private ResponseEntity<JsonNode> mallPost(TestUser user, String path, Object body, String key) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return TestHttpSupport.post(restTemplate, url(path), body, headers);
    }

    private String activityStatus(String activityId) {
        return jdbcTemplate.queryForObject("SELECT status FROM flash_sale_activities WHERE id = ?",
                String.class, activityId);
    }

    private long lockedStock(String storeId, String skuId) {
        return jdbcTemplate.queryForObject("SELECT locked FROM inventory WHERE store_id = ? "
                + "AND sku_id = ?", Long.class, storeId, skuId);
    }

    private String recordStatus(String recordId) {
        return jdbcTemplate.queryForObject("SELECT status FROM flash_sale_records WHERE id = ?",
                String.class, recordId);
    }

    private void assertInventoryNonNegative(String skuId) {
        Map<String, Object> inv = jdbcTemplate.queryForMap(
                "SELECT on_hand, reserved, locked FROM inventory WHERE sku_id = ?", skuId);
        long onHand = ((Number) inv.get("on_hand")).longValue();
        long reserved = ((Number) inv.get("reserved")).longValue();
        long locked = ((Number) inv.get("locked")).longValue();
        assertTrue(onHand >= 0 && reserved >= 0 && locked >= 0 && onHand - reserved - locked >= 0);
    }

    private void waitUntil(java.util.function.BooleanSupplier condition, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AssertionError(ex);
            }
        }
        assertTrue(condition.getAsBoolean(), "condition not met within timeout");
    }

    private record SkuFixture(String productId, String skuId) {
    }
}
