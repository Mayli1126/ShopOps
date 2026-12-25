package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.PaymentTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaymentCancelConcurrencyIT extends PaymentTestBase {

    @Test
    void m06CancelPendingPaymentReleasesInventoryOnceAndLateCallbackCannotRevive() {
        TestUser user = newUser("cancel_pay");
        PaymentSetup s = setUpPayment(user, "Cancel Paid", 2600, 2, 10);
        payOrder(user, s.order().orderId(), "cancel-pay-key-1");
        ResponseEntity<JsonNode> cancel = cancelOrder(user, s.order().orderId(), "cancel-pay-key-2");
        assertEquals(200, cancel.getStatusCode().value(), String.valueOf(cancel.getBody()));
        assertEquals("CANCELLED", cancel.getBody().path("data").path("status").asText());
        assertEquals("CANCELLED", paymentRow(s.order().orderId()).get("status"));
        assertNull(paymentRow(s.order().orderId()).get("paid_at"));
        Map<String, Object> inv = jdbcTemplate.queryForMap(
                "SELECT on_hand, reserved, locked FROM inventory WHERE sku_id = ?", s.product().skuId());
        assertEquals(10L, ((Number) inv.get("on_hand")).longValue());
        assertEquals(0L, ((Number) inv.get("reserved")).longValue());
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_RELEASE'", s.store(), s.order().orderId()));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.cancelled' AND aggregate_id = ?", s.store(), s.order().orderId()));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'payment.callback.processed'", s.store()));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? AND action = 'PAYMENT_CANCELLED'",
                s.store()));

        String lateId = "cb-cancel-late-" + UuidV7.nextString();
        SignedCallback late = signedCallback(lateId, "payment.succeeded",
                callbackPayload(s.order(), 1, s.order().payableCents()), Instant.now());
        ResponseEntity<JsonNode> lateResponse = sendCallback(late);
        assertEquals(200, lateResponse.getStatusCode().value(), String.valueOf(lateResponse.getBody()));
        assertEquals("PAYMENT_EXCEPTION", lateResponse.getBody().path("data").path("outcome").asText());
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
        assertEquals("CANCELLED", paymentRow(s.order().orderId()).get("status"));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_RELEASE'", s.store(), s.order().orderId()));

        // idempotent repeat cancel does not release again
        ResponseEntity<JsonNode> repeat = cancelOrder(user, s.order().orderId(), "cancel-pay-key-2");
        assertEquals(200, repeat.getStatusCode().value());
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_RELEASE'", s.store(), s.order().orderId()));
        assertEquals("CANCELLED", paymentRow(s.order().orderId()).get("status"));
    }

    @Test
    void m06PaidOrderCannotCancelAndInventoryStaysConfirmed() {
        TestUser user = newUser("cancel_paid");
        PaymentSetup s = setUpPayment(user, "Cancel Already Paid", 1900, 1, 10);
        payOrder(user, s.order().orderId(), "cancel-paid-key-1");
        SignedCallback success = signedCallback("cb-cpaid-" + UuidV7.nextString(), "payment.succeeded",
                callbackPayload(s.order(), 1, s.order().payableCents()), Instant.now());
        assertEquals("PROCESSED", sendCallback(success).getBody().path("data").path("outcome").asText());
        ResponseEntity<JsonNode> cancel = cancelOrder(user, s.order().orderId(), "cancel-paid-key-2");
        assertEquals(409, cancel.getStatusCode().value(), String.valueOf(cancel.getBody()));
        assertEquals("ORDER_NOT_CANCELLABLE", cancel.getBody().path("code").asText());
        assertEquals("PAID", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
        assertEquals("SUCCEEDED", paymentRow(s.order().orderId()).get("status"));
        Map<String, Object> inv = jdbcTemplate.queryForMap(
                "SELECT on_hand, reserved FROM inventory WHERE sku_id = ?", s.product().skuId());
        assertEquals(9L, ((Number) inv.get("on_hand")).longValue());
        assertEquals(0L, ((Number) inv.get("reserved")).longValue());
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_RELEASE'", s.store(), s.order().orderId()));
    }

    @Test
    void m06CancelAndTimeoutWithoutPaymentDoNotCreatePaymentRows() {
        TestUser user = newUser("cancel_nopay");
        String store = newStore("Cancel No Pay Store");
        String category = newCategory("Cancel No Pay Category");
        setPaymentOrderConfig(store, 30, 1000, 9900, 5, 24);
        ProductSku product = newOnlineProduct(store, category, "No Pay Product", 1500, 10);
        OrderFixture order1 = createOrder(user, store, product, 1);
        ResponseEntity<JsonNode> cancel = cancelOrder(user, order1.orderId(), "cancel-nopay-key-1");
        assertEquals(200, cancel.getStatusCode().value(), String.valueOf(cancel.getBody()));
        assertEquals(0, count("SELECT COUNT(*) FROM payments WHERE order_id = ?", order1.orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_RELEASE'", store, order1.orderId()));

        TestUser user2 = newUser("timeout_nopay");
        OrderFixture order2 = createOrder(user2, store, product, 1);
        setOrderDeadlinePast(order2.orderId());
        assertEquals(1, orderTimeoutService.scanExpiredOrders(LocalDateTime.now(ZoneOffset.UTC)));
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, order2.orderId()));
        assertEquals(0, count("SELECT COUNT(*) FROM payments WHERE order_id = ?", order2.orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_RELEASE'", store, order2.orderId()));
    }

    @Test
    void concurrentCancelAndSuccessCallbackHaveSingleOutcome() throws Exception {
        TestUser user = newUser("race_cancel_pay");
        PaymentSetup s = setUpPayment(user, "Race Cancel Pay", 2400, 1, 10);
        payOrder(user, s.order().orderId(), "race-cancel-pay-1");
        SignedCallback success = signedCallback("cb-race-" + UuidV7.nextString(), "payment.succeeded",
                callbackPayload(s.order(), 1, s.order().payableCents()), Instant.now());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            futures.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return cancelOrder(user, s.order().orderId(), "race-cancel-pay-2");
            }));
            futures.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return sendCallback(success);
            }));
            start.countDown();
            List<ResponseEntity<JsonNode>> responses = new ArrayList<>();
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                responses.add(future.get(30, TimeUnit.SECONDS));
            }
            ResponseEntity<JsonNode> cancelResponse = responses.get(0);
            ResponseEntity<JsonNode> callbackResponse = responses.get(1);
            assertEquals(200, callbackResponse.getStatusCode().value(), String.valueOf(callbackResponse.getBody()));
            String callbackOutcome = callbackResponse.getBody().path("data").path("outcome").asText();
            String finalStatus = jdbcTemplate.queryForObject(
                    "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId());
            Map<String, Object> inv = jdbcTemplate.queryForMap(
                    "SELECT on_hand, reserved FROM inventory WHERE sku_id = ?", s.product().skuId());
            assertEquals(0L, ((Number) inv.get("reserved")).longValue());
            int confirms = count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                    + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId());
            int releases = count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                    + "AND change_type = 'ORDER_RELEASE'", s.store(), s.order().orderId());
            if ("PAID".equals(finalStatus)) {
                assertEquals("PROCESSED", callbackOutcome);
                assertEquals(409, cancelResponse.getStatusCode().value());
                assertEquals("ORDER_NOT_CANCELLABLE", cancelResponse.getBody().path("code").asText());
                assertEquals("SUCCEEDED", paymentRow(s.order().orderId()).get("status"));
                assertEquals(9L, ((Number) inv.get("on_hand")).longValue());
                assertEquals(1, confirms);
                assertEquals(0, releases);
                assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                        + "AND event_type = 'order.paid' AND aggregate_id = ?", s.store(), s.order().orderId()));
            } else {
                assertEquals("CANCELLED", finalStatus);
                assertEquals("PAYMENT_EXCEPTION", callbackOutcome);
                assertEquals(200, cancelResponse.getStatusCode().value());
                assertEquals("CANCELLED", paymentRow(s.order().orderId()).get("status"));
                assertEquals(10L, ((Number) inv.get("on_hand")).longValue());
                assertEquals(0, confirms);
                assertEquals(1, releases);
                assertEquals(1, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? AND order_id = ? "
                        + "AND anomaly_type = 'PAYMENT_EXCEPTION'", s.store(), s.order().orderId()));
                assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                        + "AND event_type = 'order.paid'", s.store()));
            }
            assertTrue(inv.get("reserved") != null);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentDuplicateCallbacksProcessExactlyOnce() throws Exception {
        TestUser user = newUser("race_dup_cb");
        PaymentSetup s = setUpPayment(user, "Race Duplicate Callback", 2100, 1, 10);
        payOrder(user, s.order().orderId(), "race-dup-pay-1");
        SignedCallback success = signedCallback("cb-race-dup-" + UuidV7.nextString(), "payment.succeeded",
                callbackPayload(s.order(), 1, s.order().payableCents()), Instant.now());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return sendCallback(success);
                }));
            }
            start.countDown();
            int processed = 0;
            int duplicate = 0;
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                ResponseEntity<JsonNode> response = future.get(30, TimeUnit.SECONDS);
                assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
                String outcome = response.getBody().path("data").path("outcome").asText();
                if ("PROCESSED".equals(outcome)) {
                    processed++;
                } else if ("DUPLICATE".equals(outcome)) {
                    duplicate++;
                } else {
                    throw new AssertionError("Unexpected outcome: " + outcome);
                }
            }
            assertEquals(1, processed);
            assertEquals(1, duplicate);
            assertEquals("PAID", jdbcTemplate.queryForObject(
                    "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
            assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                    + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));
            assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                    + "AND event_type = 'order.paid' AND aggregate_id = ?", s.store(), s.order().orderId()));
            assertEquals(1, count("SELECT COUNT(*) FROM processed_events"));
        } finally {
            pool.shutdownNow();
        }
    }
}
