package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.LogisticsTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MallReceiptReviewIT extends LogisticsTestBase {

    @Test
    void m08ConfirmReceiptCompletes() {
        TestUser user = newUser("receipt_flow");
        TestUser other = newUser("receipt_other");

        // DELIVERED -> COMPLETED, delivered_at preserved.
        ShippedSetup delivered = createShippedOrder(user, "Receipt Delivered", 2300, 1, 10);
        Instant deliveredAt = Instant.now().plusSeconds(20).truncatedTo(ChronoUnit.MILLIS);
        ResponseEntity<JsonNode> deliveredCb = deliverViaCallback(delivered, deliveredAt);
        assertEquals(200, deliveredCb.getStatusCode().value(), String.valueOf(deliveredCb.getBody()));
        assertEquals("DELIVERED", deliveredCb.getBody().path("data").path("order_status").asText());
        String orderA = delivered.order().orderId();
        String keyA = "t10-confirm-delivered-1";
        ResponseEntity<JsonNode> confirmA = confirmReceipt(user, orderA, keyA);
        assertEquals(200, confirmA.getStatusCode().value(), String.valueOf(confirmA.getBody()));
        JsonNode dataA = confirmA.getBody().path("data");
        assertEquals("COMPLETED", dataA.path("status").asText());
        assertFalse(dataA.path("completed_at").isNull());
        assertEquals(LocalDateTime.ofInstant(deliveredAt, ZoneOffset.UTC),
                LocalDateTime.parse(dataA.path("delivered_at").asText()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.completed' AND aggregate_id = ?", delivered.store(), orderA));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.delivered' AND aggregate_id = ?", delivered.store(), orderA));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ORDER_COMPLETED' AND biz_id = ?", delivered.store(), orderA));
        assertEquals("DELIVERED", jdbcTemplate.queryForObject(
                "SELECT status FROM logistics WHERE id = ?", String.class, delivered.logisticsId()));
        String completedAtA = dataA.path("completed_at").asText();
        int orderAEvents = count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND aggregate_id = ?", delivered.store(), orderA);

        ResponseEntity<JsonNode> replayA = confirmReceipt(user, orderA, keyA);
        assertEquals(200, replayA.getStatusCode().value());
        assertEquals(completedAtA, replayA.getBody().path("data").path("completed_at").asText());
        assertEquals("COMPLETED", replayA.getBody().path("data").path("status").asText());
        assertEquals(orderAEvents, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND aggregate_id = ?", delivered.store(), orderA));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ORDER_COMPLETED' AND biz_id = ?", delivered.store(), orderA));

        ResponseEntity<JsonNode> newKeyA = confirmReceipt(user, orderA, keyA + "-new");
        assertEquals(200, newKeyA.getStatusCode().value(), String.valueOf(newKeyA.getBody()));
        assertEquals("COMPLETED", newKeyA.getBody().path("data").path("status").asText());
        assertEquals(orderAEvents, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND aggregate_id = ?", delivered.store(), orderA));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ORDER_COMPLETED' AND biz_id = ?", delivered.store(), orderA));

        // SHIPPED -> COMPLETED writes delivered_at/order.delivered then order.completed; logistics untouched.
        ShippedSetup shipped = createShippedOrder(user, "Receipt Shipped", 2400, 1, 10);
        String orderB = shipped.order().orderId();
        ResponseEntity<JsonNode> otherUser = confirmReceipt(other, orderB, "t10-confirm-other-1");
        assertEquals(404, otherUser.getStatusCode().value(), String.valueOf(otherUser.getBody()));
        assertEquals("NOT_FOUND", otherUser.getBody().path("code").asText());
        assertEquals("SHIPPED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, orderB));

        ResponseEntity<JsonNode> confirmB = confirmReceipt(user, orderB, "t10-confirm-shipped-1");
        assertEquals(200, confirmB.getStatusCode().value(), String.valueOf(confirmB.getBody()));
        JsonNode dataB = confirmB.getBody().path("data");
        assertEquals("COMPLETED", dataB.path("status").asText());
        assertFalse(dataB.path("delivered_at").isNull());
        assertFalse(dataB.path("completed_at").isNull());
        assertEquals(LocalDateTime.parse(dataB.path("delivered_at").asText()),
                LocalDateTime.parse(dataB.path("completed_at").asText()));
        Map<String, Object> orderRowB = jdbcTemplate.queryForMap(
                "SELECT status, delivered_at, completed_at FROM orders WHERE id = ?", orderB);
        assertEquals("COMPLETED", orderRowB.get("status"));
        assertNotNull(orderRowB.get("delivered_at"));
        assertNotNull(orderRowB.get("completed_at"));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.delivered' AND aggregate_id = ?", shipped.store(), orderB));
        Map<String, Object> deliveredEvent = jdbcTemplate.queryForMap(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.order_id')) AS order_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.logistics_id')) AS logistics_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.delivered_at')) AS delivered_at "
                        + "FROM outbox_events WHERE store_id = ? AND event_type = 'order.delivered' "
                        + "AND aggregate_id = ?", shipped.store(), orderB);
        assertEquals(orderB, deliveredEvent.get("order_id"));
        assertEquals(shipped.logisticsId(), deliveredEvent.get("logistics_id"));
        assertTrue(String.valueOf(deliveredEvent.get("delivered_at")).endsWith("Z"));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.completed' AND aggregate_id = ?", shipped.store(), orderB));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ORDER_DELIVERED' AND biz_id = ?", shipped.store(), orderB));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ORDER_COMPLETED' AND biz_id = ?", shipped.store(), orderB));
        assertEquals("CREATED", jdbcTemplate.queryForObject(
                "SELECT status FROM logistics WHERE id = ?", String.class, shipped.logisticsId()));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT delivered_at FROM logistics WHERE id = ?", Timestamp.class,
                shipped.logisticsId()));

        // Other states / missing key / unknown order.
        PaidSetup paid = createPaidOrder(user, "Receipt Paid", 2200, 1, 10);
        ResponseEntity<JsonNode> paidConfirm = confirmReceipt(user, paid.order().orderId(),
                "t10-confirm-paid-1");
        assertEquals(409, paidConfirm.getStatusCode().value());
        assertEquals("STATE_CONFLICT", paidConfirm.getBody().path("code").asText());
        ResponseEntity<JsonNode> missingKey = confirmReceipt(user, orderB, null);
        assertEquals(400, missingKey.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", missingKey.getBody().path("code").asText());
        assertEquals(404, confirmReceipt(user, UuidV7.nextString(), "t10-confirm-unknown-1")
                .getStatusCode().value());
    }

    @Test
    void autoCompleteScanCompletesEligibleDeliveredOrdersRespectingConfig() {
        TestUser user = newUser("auto_complete");

        ShippedSetup twoDays = createShippedOrder(user, "Auto Two Days", 2300, 1, 10);
        setPaymentOrderConfigWithAutoComplete(twoDays.store(), 5, 2);
        Instant deliveredAtA = Instant.now().plusSeconds(10).truncatedTo(ChronoUnit.MILLIS);
        assertEquals(200, deliverViaCallback(twoDays, deliveredAtA).getStatusCode().value());
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
        updateOrderDeliveredAt(twoDays.order().orderId(), now.minusDays(1));

        ShippedSetup zeroDays = createShippedOrder(user, "Auto Zero Days", 2400, 1, 10);
        setPaymentOrderConfigWithAutoComplete(zeroDays.store(), 5, 0);
        Instant deliveredAtB = Instant.now().plusSeconds(11).truncatedTo(ChronoUnit.MILLIS);
        assertEquals(200, deliverViaCallback(zeroDays, deliveredAtB).getStatusCode().value());
        updateOrderDeliveredAt(zeroDays.order().orderId(), now.minusMinutes(1));

        ShippedSetup stillShipped = createShippedOrder(user, "Auto Still Shipped", 2500, 1, 10);
        setPaymentOrderConfigWithAutoComplete(stillShipped.store(), 5, 0);
        updateOrderDeliveredAt(stillShipped.order().orderId(), null);

        int firstScan = orderAutoCompleteService.scanAutoCompleteOrders(now);
        assertTrue(firstScan >= 1);
        assertEquals("COMPLETED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, zeroDays.order().orderId()));
        assertEquals("DELIVERED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, twoDays.order().orderId()));
        assertEquals("SHIPPED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, stillShipped.order().orderId()));

        Map<String, Object> completedB = jdbcTemplate.queryForMap(
                "SELECT status, delivered_at, completed_at FROM orders WHERE id = ?",
                zeroDays.order().orderId());
        assertEquals("COMPLETED", completedB.get("status"));
        assertNotNull(completedB.get("delivered_at"));
        assertNotNull(completedB.get("completed_at"));
        JsonNode completedBView = ownerGet(user, "/api/mall/orders/" + zeroDays.order().orderId())
                .getBody().path("data");
        assertEquals("COMPLETED", completedBView.path("status").asText());
        assertEquals(now.minusMinutes(1),
                LocalDateTime.parse(completedBView.path("delivered_at").asText()));
        assertEquals(now, LocalDateTime.parse(completedBView.path("completed_at").asText()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.completed' AND aggregate_id = ?",
                zeroDays.store(), zeroDays.order().orderId()));
        assertEquals("AUTO_COMPLETE", jdbcTemplate.queryForObject(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.source')) FROM outbox_events "
                        + "WHERE store_id = ? AND event_type = 'order.completed' AND aggregate_id = ?",
                String.class, zeroDays.store(), zeroDays.order().orderId()));
        Map<String, Object> auditB = jdbcTemplate.queryForMap(
                "SELECT actor_type, source, after_json FROM audit_logs WHERE store_id = ? "
                        + "AND action = 'ORDER_COMPLETED' AND biz_id = ?",
                zeroDays.store(), zeroDays.order().orderId());
        assertEquals("SYSTEM", auditB.get("actor_type"));
        assertEquals("ORDER_AUTO_COMPLETE", auditB.get("source"));

        // Second scan at same time does not double-complete.
        orderAutoCompleteService.scanAutoCompleteOrders(now);
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.completed' AND aggregate_id = ?",
                zeroDays.store(), zeroDays.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ORDER_COMPLETED' AND biz_id = ?",
                zeroDays.store(), zeroDays.order().orderId()));

        // Two-day order becomes eligible after threshold.
        LocalDateTime later = now.plusDays(1).plusMinutes(1);
        int secondScan = orderAutoCompleteService.scanAutoCompleteOrders(later);
        assertTrue(secondScan >= 1);
        assertEquals("COMPLETED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, twoDays.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.completed' AND aggregate_id = ?",
                twoDays.store(), twoDays.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ORDER_COMPLETED' AND biz_id = ?",
                twoDays.store(), twoDays.order().orderId()));
        assertEquals("DELIVERED", jdbcTemplate.queryForObject(
                "SELECT status FROM logistics WHERE id = ?", String.class,
                twoDays.logisticsId()));
        assertEquals("SHIPPED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class,
                stillShipped.order().orderId()));
    }

    @Test
    void m08ReviewOnlyCompleted() {
        TestUser user = newUser("review_flow");
        TestUser other = newUser("review_other");
        TwoItemSetup setup = createCompletedTwoItemOrder(user, "Review Flow");
        String orderId = setup.orderId();
        String item1 = setup.itemIds().get(0);
        String item2 = setup.itemIds().get(1);
        TestUser ops = setup.ops();
        String store = setup.store();

        // Validation failures before any review exists.
        ResponseEntity<JsonNode> badRatingLow = createReview(user, orderId,
                "t10-rev-bad-1", reviewBody(item1, 0, null, null));
        assertEquals(400, badRatingLow.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", badRatingLow.getBody().path("code").asText());
        assertEquals(400, createReview(user, orderId, "t10-rev-bad-2",
                reviewBody(item1, 6, null, null)).getStatusCode().value());
        assertEquals(400, createReview(user, orderId, "t10-rev-bad-3",
                reviewBody(item1, null, null, null)).getStatusCode().value());
        assertEquals(400, createReview(user, orderId, "t10-rev-bad-4",
                reviewBody(item1, 5, "x".repeat(2001), null)).getStatusCode().value());
        List<String> tenImages = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tenImages.add("https://img.example/" + i + ".png");
        }
        assertEquals(400, createReview(user, orderId, "t10-rev-bad-5",
                reviewBody(item1, 5, null, tenImages)).getStatusCode().value());
        assertEquals(400, createReview(user, orderId, "t10-rev-bad-6",
                reviewBody(item1, 5, null, List.of("x".repeat(1025)))).getStatusCode().value());
        assertEquals(400, createReview(user, orderId, "t10-rev-bad-7",
                reviewBody("not-a-uuid", 5, null, null)).getStatusCode().value());
        ResponseEntity<JsonNode> unknownItem = createReview(user, orderId, "t10-rev-bad-8",
                reviewBody(UuidV7.nextString(), 5, null, null));
        assertEquals(404, unknownItem.getStatusCode().value());
        assertEquals("NOT_FOUND", unknownItem.getBody().path("code").asText());
        ResponseEntity<JsonNode> otherUser = createReview(other, orderId, "t10-rev-bad-9",
                reviewBody(item1, 5, null, null));
        assertEquals(404, otherUser.getStatusCode().value());
        ResponseEntity<JsonNode> missingKey = createReview(user, orderId, null,
                reviewBody(item1, 5, null, null));
        assertEquals(400, missingKey.getStatusCode().value());
        HttpHeaders noAuth = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null);
        noAuth.set("Idempotency-Key", "t10-rev-noauth-1");
        assertEquals(401, TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + orderId + "/reviews"),
                reviewBody(item1, 5, null, null), noAuth).getStatusCode().value());

        // Non-COMPLETED order is rejected with STATE_CONFLICT.
        ShippedSetup shipped = createShippedOrder(user, "Review Shipped", 2100, 1, 10);
        ResponseEntity<JsonNode> notCompleted = createReview(user, shipped.order().orderId(),
                "t10-rev-notcompleted-1", reviewBody(firstOrderItemId(shipped.order().orderId()), 5,
                        null, null));
        assertEquals(409, notCompleted.getStatusCode().value());
        assertEquals("STATE_CONFLICT", notCompleted.getBody().path("code").asText());

        // Valid review with content + images.
        String content = "非常喜欢<script>alert(1)</script>";
        List<String> images = List.of("https://img.example/a.png", "https://img.example/b.png");
        String reviewKey = "t10-review-item1-key";
        ResponseEntity<JsonNode> created = createReview(user, orderId, reviewKey,
                reviewBody(item1, 5, content, images));
        assertEquals(201, created.getStatusCode().value(), String.valueOf(created.getBody()));
        JsonNode review = created.getBody().path("data");
        String reviewId = review.path("id").asText();
        assertEquals(item1, review.path("order_item_id").asText());
        assertEquals(setup.productIds().get(0), review.path("product_id").asText());
        assertEquals(user.id(), review.path("user_id").asText());
        assertEquals(5, review.path("rating").asInt());
        assertEquals(content, review.path("content").asText());
        assertEquals(2, review.path("images_json").size());
        assertEquals("https://img.example/a.png", review.path("images_json").get(0).asText());
        assertEquals("PUBLISHED", review.path("status").asText());
        assertEquals(orderId, review.path("order_id").asText());
        assertEquals(store, review.path("store_id").asText());
        assertFalse(review.path("created_at").isNull());
        assertFalse(review.path("updated_at").isNull());
        assertEquals(1, count("SELECT COUNT(*) FROM product_reviews WHERE order_id = ?", orderId));
        String storedImages = jdbcTemplate.queryForObject(
                "SELECT images_json FROM product_reviews WHERE id = ?", String.class, reviewId);
        assertTrue(storedImages.contains("https://img.example/a.png"));

        String auditText = String.valueOf(jdbcTemplate.queryForList(
                "SELECT before_json, after_json FROM audit_logs WHERE store_id = ?", store));
        assertFalse(auditText.contains(content));
        assertFalse(auditText.contains("<script>"));
        Map<String, Object> audit = jdbcTemplate.queryForMap(
                "SELECT actor_type, source, after_json FROM audit_logs WHERE store_id = ? "
                        + "AND action = 'REVIEW_CREATED' AND biz_id = ?", store, reviewId);
        assertEquals("USER", audit.get("actor_type"));
        assertEquals("MALL_API", audit.get("source"));
        assertFalse(String.valueOf(audit.get("after_json")).contains(content));

        // Same key replays first 201 Review idempotently.
        ResponseEntity<JsonNode> replay = createReview(user, orderId, reviewKey,
                reviewBody(item1, 5, content, images));
        assertEquals(201, replay.getStatusCode().value(), String.valueOf(replay.getBody()));
        assertEquals(reviewId, replay.getBody().path("data").path("id").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM product_reviews WHERE order_id = ?", orderId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REVIEW_CREATED'", store));

        // Different key on same item conflicts.
        ResponseEntity<JsonNode> duplicateItem = createReview(user, orderId,
                "t10-review-item1-other-key", reviewBody(item1, 4, "更新评价", null));
        assertEquals(409, duplicateItem.getStatusCode().value(),
                String.valueOf(duplicateItem.getBody()));
        assertEquals("STATE_CONFLICT", duplicateItem.getBody().path("code").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM product_reviews WHERE order_id = ?", orderId));

        // Second item can be reviewed with optional fields omitted.
        ResponseEntity<JsonNode> second = createReview(user, orderId, "t10-review-item2-key",
                reviewBody(item2, 4, null, null));
        assertEquals(201, second.getStatusCode().value(), String.valueOf(second.getBody()));
        assertTrue(second.getBody().path("data").path("content").isNull());
        assertTrue(second.getBody().path("data").path("images_json").isNull());
        assertEquals(2, count("SELECT COUNT(*) FROM product_reviews WHERE order_id = ?", orderId));

        JsonNode detail = ownerGet(user, "/api/mall/orders/" + orderId).getBody().path("data");
        assertEquals(2, detail.path("reviews").size());
        JsonNode summaries = ownerGet(user, "/api/mall/orders").getBody().path("data").path("items");
        JsonNode summary = null;
        for (JsonNode candidate : summaries) {
            if (orderId.equals(candidate.path("id").asText())) {
                summary = candidate;
            }
        }
        assertNotNull(summary);
        assertFalse(summary.has("reviews"));
        assertFalse(summary.has("items"));
        assertFalse(summary.has("payments"));
        assertFalse(summary.has("refunds"));
        assertTrue(summary.has("has_active_refund"));
        assertTrue(summary.has("latest_payment"));
    }

    @Test
    void m08SameOrderItemOnlyOnce() {
        TestUser user = newUser("review_once");
        PaidSetup paid = createPaidOrder(user, "Review Once", 1700, 1, 10);
        TestUser ops = newOpsUser(paid.store(), "STORE_ADMIN", "review_once_ops");
        assertEquals(200, shipOrder(ops, paid.store(), paid.order().orderId(),
                "t10-review-once-ship", null).getStatusCode().value());
        assertEquals(200, confirmReceipt(user, paid.order().orderId(), "t10-review-once-confirm")
                .getStatusCode().value());
        String itemId = firstOrderItemId(paid.order().orderId());
        ResponseEntity<JsonNode> first = createReview(user, paid.order().orderId(),
                "t10-review-once-key-1", reviewBody(itemId, 5, "第一次评价", null));
        assertEquals(201, first.getStatusCode().value(), String.valueOf(first.getBody()));
        String reviewId = first.getBody().path("data").path("id").asText();
        ResponseEntity<JsonNode> second = createReview(user, paid.order().orderId(),
                "t10-review-once-key-2", reviewBody(itemId, 3, "第二次评价", null));
        assertEquals(409, second.getStatusCode().value(), String.valueOf(second.getBody()));
        assertEquals("STATE_CONFLICT", second.getBody().path("code").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM product_reviews WHERE order_item_id = ?",
                itemId));
        assertEquals(reviewId, jdbcTemplate.queryForObject(
                "SELECT id FROM product_reviews WHERE order_item_id = ?", String.class, itemId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REVIEW_CREATED'", paid.store()));
        ResponseEntity<JsonNode> replay = createReview(user, paid.order().orderId(),
                "t10-review-once-key-1", reviewBody(itemId, 5, "第一次评价", null));
        assertEquals(201, replay.getStatusCode().value());
        assertEquals(reviewId, replay.getBody().path("data").path("id").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM product_reviews WHERE order_item_id = ?",
                itemId));
    }

    private TwoItemSetup createCompletedTwoItemOrder(TestUser user, String prefix) {
        String store = newStore(prefix + " Store");
        String category = newCategory(prefix + " Category");
        setPaymentOrderConfig(store, 30, 1000, 9900, 5, 24);
        ProductSku p1 = newOnlineProduct(store, category, prefix + " Product 1", 1000, 10);
        ProductSku p2 = newOnlineProduct(store, category, prefix + " Product 2", 1200, 10);
        String addressId = insertAddress(user.id(), "收件人", "13800138000", "评价测试地址");
        addCartItemDirect(user.id(), store, p1.skuId(), 1);
        addCartItemDirect(user.id(), store, p2.skuId(), 1);
        HttpHeaders createHeaders = TestHttpSupport.headers(TestHttpSupport.uniqueIp(),
                user.token(), null, null);
        createHeaders.set("Idempotency-Key", "t10-two-order-" + UuidV7.nextString());
        ResponseEntity<JsonNode> create = TestHttpSupport.post(restTemplate,
                url("/api/mall/orders"),
                TestHttpSupport.map("store_id", store, "address_id", addressId), createHeaders);
        assertEquals(201, create.getStatusCode().value(), String.valueOf(create.getBody()));
        String orderId = create.getBody().path("data").path("id").asText();
        String suffix = UuidV7.nextString();
        assertEquals(200, payOrder(user, orderId, "t10-two-pay-" + suffix).getStatusCode().value());
        assertEquals(200, mockCallback(user, orderId, "t10-two-cb-" + suffix, "SUCCESS")
                .getStatusCode().value());

        TestUser ops = newOpsUser(store, "STORE_ADMIN", prefix + "_ops");
        assertEquals(200, shipOrder(ops, store, orderId, "t10-two-ship-" + suffix, null)
                .getStatusCode().value());
        ResponseEntity<JsonNode> confirm = confirmReceipt(user, orderId, "t10-two-confirm-" + suffix);
        assertEquals(200, confirm.getStatusCode().value(), String.valueOf(confirm.getBody()));
        assertEquals("COMPLETED", confirm.getBody().path("data").path("status").asText());

        List<Map<String, Object>> items = jdbcTemplate.queryForList(
                "SELECT id, product_id FROM order_items WHERE order_id = ? ORDER BY id ASC", orderId);
        assertEquals(2, items.size());
        List<String> itemIds = List.of(
                String.valueOf(items.get(0).get("id")),
                String.valueOf(items.get(1).get("id")));
        List<String> productIds = new ArrayList<>();
        productIds.add(String.valueOf(items.get(0).get("product_id")));
        productIds.add(String.valueOf(items.get(1).get("product_id")));
        return new TwoItemSetup(store, orderId, itemIds, productIds, ops);
    }

    private record TwoItemSetup(String store, String orderId, List<String> itemIds,
                                List<String> productIds, TestUser ops) {
    }
}
