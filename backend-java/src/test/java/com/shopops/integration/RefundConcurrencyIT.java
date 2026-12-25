package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.RefundTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RefundConcurrencyIT extends RefundTestBase {

    @Test
    void concurrentSuccessCallbacksRestockAndCancelOnce() throws Exception {
        TestUser user = newUser("t12_race_cb");
        PaidSetup paid = createPaidOrder(user, "T12 Race Callback", 2500, 1, 10);
        String store = paid.store();
        String orderId = paid.order().orderId();
        String itemId = firstOrderItemId(orderId);
        TestUser approver = newOpsUser(store, "APPROVER", "t12_race_cb_appr");
        ResponseEntity<JsonNode> req = requestRefund(user, orderId, "t12-race-cb-req",
                "REFUND_ONLY", "BUYER_REMORSE", null, itemId);
        String refundId = req.getBody().path("data").path("id").asText();
        String approvalId = req.getBody().path("data").path("approval_id").asText();
        assertEquals(200, approve(approver, store, approvalId, "t12-race-cb-approve")
                .getStatusCode().value());
        String paymentRefundNo = String.valueOf(refundRow(refundId).get("payment_refund_no"));
        String callbackId = "t12-race-cb-" + UuidV7.nextString();
        var callback = signRefundCallback(callbackId, "refund.succeeded", refundId, orderId, 3500,
                paymentRefundNo, "EXT-RACE-1", null, Instant.now(), Instant.now());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return sendCallback(callback);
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
            assertEquals("SUCCEEDED", refundRow(refundId).get("status"));
            assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                    "SELECT status FROM orders WHERE id = ?", String.class, orderId));
            assertEquals(3500L, ((Number) jdbcTemplate.queryForMap(
                    "SELECT refunded_cents FROM orders WHERE id = ?", orderId)
                    .get("refunded_cents")).longValue());
            assertEquals(10L, inventoryOnHand(store, paid.product().skuId()));
            assertEquals(1, refundRestockLogs(refundId));
            assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                    + "AND event_type = 'refund.succeeded' AND aggregate_id = ?", store, refundId));
            assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                    + "AND event_type = 'order.cancelled' AND aggregate_id = ?", store, orderId));
            assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                    + "AND action = 'REFUND_SUCCEEDED' AND biz_id = ?", store, refundId));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentInspectionSameKeyRestocksOnce() throws Exception {
        TestUser user = newUser("t12_race_insp");
        ShippedSetup shipped = createShippedOrder(user, "T12 Race Inspect", 2500, 1, 10);
        setRefundConfig(shipped.store(), 7, 10000);
        String store = shipped.store();
        String orderId = shipped.order().orderId();
        String itemId = firstOrderItemId(orderId);
        TestUser opsUser = newOpsUser(store, "OPS", "t12_race_insp_ops");
        TestUser approver = newOpsUser(store, "APPROVER", "t12_race_insp_appr");
        assertEquals(200, deliverViaCallback(shipped,
                Instant.now().plusSeconds(20).truncatedTo(ChronoUnit.MILLIS)).getStatusCode().value());
        ResponseEntity<JsonNode> req = requestRefund(user, orderId, "t12-race-insp-req",
                "RETURN_REFUND", "QUALITY_ISSUE", null, itemId);
        String refundId = req.getBody().path("data").path("id").asText();
        String approvalId = req.getBody().path("data").path("approval_id").asText();
        assertEquals(200, approve(approver, store, approvalId, "t12-race-insp-approve")
                .getStatusCode().value());
        assertEquals(200, submitReturnShipment(user, refundId, "t12-race-insp-ship", "RT-RACE-1")
                .getStatusCode().value());
        assertEquals(200, opsReturnReceived(opsUser, store, refundId, "t12-race-insp-recv")
                .getStatusCode().value());
        assertEquals(9L, inventoryOnHand(store, shipped.product().skuId()));

        String key = "t12-race-inspect-pass-key";
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return opsInspection(opsUser, store, refundId, key, "PASS", "并发质检",
                            java.util.Map.of("photos", List.of("https://img.example/race.png")));
                }));
            }
            start.countDown();
            int ok = 0;
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                ResponseEntity<JsonNode> response = future.get(30, TimeUnit.SECONDS);
                if (response.getStatusCode().value() == 200) {
                    ok++;
                } else if (response.getStatusCode().value() == 409) {
                    assertEquals("REQUEST_IN_PROGRESS", response.getBody().path("code").asText());
                } else {
                    throw new AssertionError("Unexpected inspection response: "
                            + response.getStatusCode() + " " + response.getBody());
                }
            }
            assertTrue(ok >= 1);
            assertEquals("REFUNDING", refundRow(refundId).get("status"));
            assertEquals("MOCKREFUND-" + refundId, String.valueOf(
                    refundRow(refundId).get("payment_refund_no")));
            assertEquals(10L, inventoryOnHand(store, shipped.product().skuId()));
            assertEquals(1, refundRestockLogs(refundId));
            assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                    + "AND event_type = 'return.inspection.updated'", store));
            assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                    + "AND action = 'REFUND_RESTOCKED' AND biz_id = ?", store, refundId));
            ResponseEntity<JsonNode> overwrite = opsInspection(opsUser, store, refundId,
                    "t12-race-insp-overwrite", "FAIL", "覆盖尝试", null);
            assertEquals(409, overwrite.getStatusCode().value());
            assertEquals("REFUND_STATE_CONFLICT", overwrite.getBody().path("code").asText());
            assertEquals(1, refundRestockLogs(refundId));
            assertEquals(10L, inventoryOnHand(store, shipped.product().skuId()));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentCancelSameKeyCancelsApprovalOnce() throws Exception {
        TestUser user = newUser("t12_race_cancel");
        PaidSetup paid = createPaidOrder(user, "T12 Race Cancel", 2500, 1, 10);
        String store = paid.store();
        String orderId = paid.order().orderId();
        String itemId = firstOrderItemId(orderId);
        ResponseEntity<JsonNode> req = requestRefund(user, orderId, "t12-race-cancel-req",
                "REFUND_ONLY", "BUYER_REMORSE", null, itemId);
        String refundId = req.getBody().path("data").path("id").asText();
        String approvalId = req.getBody().path("data").path("approval_id").asText();
        String key = "t12-race-cancel-key";
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return cancelRefund(user, refundId, key);
                }));
            }
            start.countDown();
            int ok = 0;
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                ResponseEntity<JsonNode> response = future.get(30, TimeUnit.SECONDS);
                if (response.getStatusCode().value() == 200) {
                    ok++;
                    assertEquals("CANCELLED", response.getBody().path("data").path("status").asText());
                } else if (response.getStatusCode().value() == 409) {
                    assertEquals("REQUEST_IN_PROGRESS", response.getBody().path("code").asText());
                } else {
                    throw new AssertionError("Unexpected cancel response: "
                            + response.getStatusCode() + " " + response.getBody());
                }
            }
            assertTrue(ok >= 1);
            assertEquals("CANCELLED", refundRow(refundId).get("status"));
            assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                    "SELECT status FROM approval_requests WHERE id = ?", String.class, approvalId));
            assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                    + "AND event_type = 'CANCELLED'", approvalId));
            assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                    + "AND action = 'REFUND_CANCELLED' AND biz_id = ?", store, refundId));
        } finally {
            pool.shutdownNow();
        }
    }
}
