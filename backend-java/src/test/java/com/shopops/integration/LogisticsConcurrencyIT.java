package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.LogisticsTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogisticsConcurrencyIT extends LogisticsTestBase {

    @Test
    void concurrentShipSameKeyAndDifferentKeysCreateOneOriginalLogistics() throws Exception {
        TestUser user = newUser("ship_race");
        PaidSetup paidSameKey = createPaidOrder(user, "Ship Race Same", 2100, 1, 10);
        TestUser ops = newOpsUser(paidSameKey.store(), "STORE_ADMIN", "ship_race_ops");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return shipOrder(ops, paidSameKey.store(), paidSameKey.order().orderId(),
                            "t10-ship-race-same-key", null);
                }));
            }
            start.countDown();
            int ok = 0;
            String logisticsId = null;
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                ResponseEntity<JsonNode> response = future.get(30, TimeUnit.SECONDS);
                if (response.getStatusCode().value() == 200) {
                    ok++;
                    String id = response.getBody().path("data").path("id").asText();
                    if (logisticsId == null) {
                        logisticsId = id;
                    } else {
                        assertEquals(logisticsId, id);
                    }
                } else if (response.getStatusCode().value() == 409) {
                    assertEquals("REQUEST_IN_PROGRESS", response.getBody().path("code").asText());
                } else {
                    throw new AssertionError("Unexpected ship response: "
                            + response.getStatusCode() + " " + response.getBody());
                }
            }
            assertTrue(ok >= 1);
            assertEquals(1, count("SELECT COUNT(*) FROM logistics WHERE order_id = ?",
                    paidSameKey.order().orderId()));
            assertEquals(1, count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?",
                    logisticsId));
            assertEquals(1, count("SELECT COUNT(*) FROM notifications WHERE store_id = ?",
                    paidSameKey.store()));
            assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                    + "AND event_type = 'order.shipped' AND aggregate_id = ?",
                    paidSameKey.store(), paidSameKey.order().orderId()));
            assertEquals("SHIPPED", jdbcTemplate.queryForObject(
                    "SELECT status FROM orders WHERE id = ?", String.class,
                    paidSameKey.order().orderId()));

            // Different keys race: one succeeds, the other observes non-PAID STATE_CONFLICT.
            PaidSetup paidDiffKey = createPaidOrder(user, "Ship Race Diff", 2200, 1, 10);
            TestUser ops2 = newOpsUser(paidDiffKey.store(), "STORE_ADMIN", "ship_race_ops2");
            CountDownLatch start2 = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> diffFutures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                final int idx = i;
                diffFutures.add(pool.submit(() -> {
                    start2.await(5, TimeUnit.SECONDS);
                    return shipOrder(ops2, paidDiffKey.store(), paidDiffKey.order().orderId(),
                            "t10-ship-race-diff-" + idx, null);
                }));
            }
            start2.countDown();
            int diffOk = 0;
            int conflicts = 0;
            for (Future<ResponseEntity<JsonNode>> future : diffFutures) {
                ResponseEntity<JsonNode> response = future.get(30, TimeUnit.SECONDS);
                if (response.getStatusCode().value() == 200) {
                    diffOk++;
                } else if (response.getStatusCode().value() == 409) {
                    assertEquals("STATE_CONFLICT", response.getBody().path("code").asText());
                    conflicts++;
                } else {
                    throw new AssertionError("Unexpected ship response: "
                            + response.getStatusCode() + " " + response.getBody());
                }
            }
            assertEquals(1, diffOk);
            assertEquals(1, conflicts);
            assertEquals(1, count("SELECT COUNT(*) FROM logistics WHERE order_id = ?",
                    paidDiffKey.order().orderId()));
            assertEquals(1, count("SELECT COUNT(*) FROM notifications WHERE store_id = ?",
                    paidDiffKey.store()));
            assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                    + "AND event_type = 'order.shipped' AND aggregate_id = ?",
                    paidDiffKey.store(), paidDiffKey.order().orderId()));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentDuplicateDeliveryCallbacksProcessOnce() throws Exception {
        TestUser user = newUser("delivery_race");
        ShippedSetup shipped = createShippedOrder(user, "Delivery Race", 2300, 1, 10);
        String sharedCallbackId = "t10-delivery-race-" + UuidV7.nextString();
        Instant eventTime = Instant.now().plusSeconds(30).truncatedTo(ChronoUnit.MILLIS);
        var callback = logisticsCallback(sharedCallbackId, "logistics.delivered",
                shipped.trackingNo(), eventTime, null);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return sendLogisticsCallback(callback);
                }));
            }
            start.countDown();
            List<String> outcomes = new ArrayList<>();
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                ResponseEntity<JsonNode> response = future.get(30, TimeUnit.SECONDS);
                assertEquals(200, response.getStatusCode().value(),
                        String.valueOf(response.getBody()));
                outcomes.add(response.getBody().path("data").path("outcome").asText());
            }
            assertEquals(Set.of("PROCESSED", "DUPLICATE"), Set.copyOf(outcomes));
            assertEquals(2, count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?",
                    shipped.logisticsId()));
            assertEquals("DELIVERED", jdbcTemplate.queryForObject(
                    "SELECT status FROM logistics WHERE id = ?", String.class,
                    shipped.logisticsId()));
            assertEquals("DELIVERED", jdbcTemplate.queryForObject(
                    "SELECT status FROM orders WHERE id = ?", String.class,
                    shipped.order().orderId()));
            assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                    + "AND event_type = 'order.delivered' AND aggregate_id = ?",
                    shipped.store(), shipped.order().orderId()));
            assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                    + "AND action = 'ORDER_DELIVERED' AND biz_id = ?",
                    shipped.store(), shipped.order().orderId()));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentConfirmReceiptAndAutoCompleteProduceSingleCompletion() throws Exception {
        TestUser user = newUser("complete_race");
        ShippedSetup shipped = createShippedOrder(user, "Complete Race", 2400, 1, 10);
        setPaymentOrderConfigWithAutoComplete(shipped.store(), 5, 0);
        Instant eventTime = Instant.now().plusSeconds(30).truncatedTo(ChronoUnit.MILLIS);
        assertEquals(200, deliverViaCallback(shipped, eventTime).getStatusCode().value());
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
        updateOrderDeliveredAt(shipped.order().orderId(), now.minusHours(1));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<ResponseEntity<JsonNode>> confirmFuture = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return confirmReceipt(user, shipped.order().orderId(), "t10-complete-race-key");
            });
            Future<Integer> scanFuture = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return orderAutoCompleteService.scanAutoCompleteOrders(now);
            });
            start.countDown();
            ResponseEntity<JsonNode> confirmResponse = confirmFuture.get(30, TimeUnit.SECONDS);
            assertTrue(scanFuture.get(30, TimeUnit.SECONDS) >= 0);
            assertEquals(200, confirmResponse.getStatusCode().value(),
                    String.valueOf(confirmResponse.getBody()));
            assertEquals("COMPLETED", confirmResponse.getBody().path("data").path("status").asText());
            assertEquals("COMPLETED", jdbcTemplate.queryForObject(
                    "SELECT status FROM orders WHERE id = ?", String.class,
                    shipped.order().orderId()));
            assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                    + "AND event_type = 'order.completed' AND aggregate_id = ?",
                    shipped.store(), shipped.order().orderId()));
            assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                    + "AND action = 'ORDER_COMPLETED' AND biz_id = ?",
                    shipped.store(), shipped.order().orderId()));
            assertEquals("DELIVERED", jdbcTemplate.queryForObject(
                    "SELECT status FROM logistics WHERE id = ?", String.class,
                    shipped.logisticsId()));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentReviewsDifferentKeysCreateOneReview() throws Exception {
        TestUser user = newUser("review_race");
        PaidSetup paid = createPaidOrder(user, "Review Race", 1900, 1, 10);
        TestUser ops = newOpsUser(paid.store(), "STORE_ADMIN", "review_race_ops");
        assertEquals(200, shipOrder(ops, paid.store(), paid.order().orderId(),
                "t10-review-race-ship", null).getStatusCode().value());
        assertEquals(200, confirmReceipt(user, paid.order().orderId(), "t10-review-race-confirm")
                .getStatusCode().value());
        String itemId = firstOrderItemId(paid.order().orderId());
        Map<String, Object> body = reviewBody(itemId, 5, "并发评价", null);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return createReview(user, paid.order().orderId(),
                            "t10-review-race-key-" + idx, body);
                }));
            }
            start.countDown();
            int created = 0;
            int conflicts = 0;
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                ResponseEntity<JsonNode> response = future.get(30, TimeUnit.SECONDS);
                if (response.getStatusCode().value() == 201) {
                    created++;
                } else if (response.getStatusCode().value() == 409) {
                    assertEquals("STATE_CONFLICT", response.getBody().path("code").asText());
                    conflicts++;
                } else {
                    throw new AssertionError("Unexpected review response: "
                            + response.getStatusCode() + " " + response.getBody());
                }
            }
            assertEquals(1, created);
            assertEquals(1, conflicts);
            assertEquals(1, count("SELECT COUNT(*) FROM product_reviews WHERE order_id = ?",
                    paid.order().orderId()));
            assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                    + "AND action = 'REVIEW_CREATED'", paid.store()));
            assertNotEquals(0, count("SELECT COUNT(*) FROM idempotency_records WHERE status = 'COMPLETED'"));
        } finally {
            pool.shutdownNow();
        }
    }
}
