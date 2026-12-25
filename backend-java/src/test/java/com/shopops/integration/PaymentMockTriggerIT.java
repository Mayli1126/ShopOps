package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.PaymentTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaymentMockTriggerIT extends PaymentTestBase {

    @Test
    void mockTriggerSuccessFailureReplayAndConflictUseRealCallbackPipeline() {
        TestUser user = newUser("mock_trig");
        PaymentSetup s = setUpPayment(user, "Mock Trigger", 2300, 1, 10);
        payOrder(user, s.order().orderId(), "mocktrig-pay-key-1");

        JsonNode detail = getOrder(user, s.order().orderId()).getBody().path("data");
        assertTrue(detail.path("payments").get(0).path("mock_payment").path("available").asBoolean());
        assertEquals("mock", detail.path("payments").get(0).path("mock_payment").path("provider").asText());
        assertTrue(detail.path("latest_payment").path("mock_payment").path("available").asBoolean());

        String triggerKey = "mocktrig-key-" + UuidV7.nextString();
        ResponseEntity<JsonNode> response = mockCallback(user, s.order().orderId(), triggerKey, "SUCCESS");
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode data = response.getBody().path("data");
        String callbackId = data.path("callback_id").asText();
        assertEquals(s.order().orderId(), data.path("order_id").asText());
        String paymentId = String.valueOf(paymentRow(s.order().orderId()).get("id"));
        assertEquals(paymentId, data.path("payment_id").asText());
        assertEquals(1, data.path("attempt_no").asInt());
        assertEquals("SUCCEEDED", data.path("payment_status").asText());
        assertEquals("PAID", data.path("order_status").asText());
        assertEquals("PROCESSED", data.path("outcome").asText());
        assertTrue(data.path("reason").isNull());
        String responseText = response.getBody().toString();
        assertFalse(responseText.contains(TEST_MOCK_SECRET));
        assertFalse(responseText.toLowerCase().contains("signature"));
        assertFalse(responseText.contains("raw_body"));

        assertEquals("PAID", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
        assertEquals("SUCCEEDED", paymentRow(s.order().orderId()).get("status"));
        assertEquals(callbackId, paymentRow(s.order().orderId()).get("callback_id"));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events"));
        String auditText = String.valueOf(jdbcTemplate.queryForList(
                "SELECT before_json, after_json FROM audit_logs WHERE store_id = ?", s.store()));
        assertFalse(auditText.contains(TEST_MOCK_SECRET));

        ResponseEntity<JsonNode> replay = mockCallback(user, s.order().orderId(), triggerKey, "SUCCESS");
        assertEquals(200, replay.getStatusCode().value());
        assertEquals(callbackId, replay.getBody().path("data").path("callback_id").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events"));

        ResponseEntity<JsonNode> conflict = mockCallback(user, s.order().orderId(), triggerKey, "FAILED");
        assertEquals(409, conflict.getStatusCode().value());
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.getBody().path("code").asText());

        TestUser user2 = newUser("mock_trig_fail");
        PaymentSetup s2 = setUpPayment(user2, "Mock Trigger Fail", 2100, 1, 10);
        payOrder(user2, s2.order().orderId(), "mocktrig-pay-key-2");
        ResponseEntity<JsonNode> failResponse = mockCallback(user2, s2.order().orderId(),
                "mocktrig-fail-key-1", "FAILED");
        assertEquals(200, failResponse.getStatusCode().value(), String.valueOf(failResponse.getBody()));
        assertEquals("PROCESSED", failResponse.getBody().path("data").path("outcome").asText());
        assertEquals("FAILED", failResponse.getBody().path("data").path("payment_status").asText());
        assertEquals("PENDING_PAYMENT", failResponse.getBody().path("data").path("order_status").asText());
        assertEquals("PENDING_PAYMENT", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s2.order().orderId()));
        assertEquals("FAILED", paymentRow(s2.order().orderId()).get("status"));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type IN ('ORDER_CONFIRM_SALE','ORDER_RELEASE')", s2.store(), s2.order().orderId()));

        JsonNode retry = payOrder(user2, s2.order().orderId(), "mocktrig-pay-key-3").getBody().path("data");
        assertEquals(2, retry.path("attempt_no").asInt());
        assertEquals("PENDING", retry.path("status").asText());
        ResponseEntity<JsonNode> success2 = mockCallback(user2, s2.order().orderId(),
                "mocktrig-success-key-2", "SUCCESS");
        assertEquals("PROCESSED", success2.getBody().path("data").path("outcome").asText());
        assertEquals("PAID", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s2.order().orderId()));
    }

    @Test
    void mockTriggerOwnerStateValidationAndProductionGate() {
        TestUser user = newUser("mock_guard");
        TestUser other = newUser("mock_guard_other");
        PaymentSetup s = setUpPayment(user, "Mock Guard", 1600, 1, 10);

        // no payment yet
        ResponseEntity<JsonNode> noPayment = mockCallback(user, s.order().orderId(),
                "mockguard-key-0001", "SUCCESS");
        assertEquals(409, noPayment.getStatusCode().value());
        assertEquals("PAYMENT_NOT_ALLOWED", noPayment.getBody().path("code").asText());

        payOrder(user, s.order().orderId(), "mockguard-pay-0001");
        ResponseEntity<JsonNode> otherUser = mockCallback(other, s.order().orderId(),
                "mockguard-key-0002", "SUCCESS");
        assertEquals(404, otherUser.getStatusCode().value());
        assertEquals("NOT_FOUND", otherUser.getBody().path("code").asText());

        ResponseEntity<JsonNode> invalidOutcome = mockCallback(user, s.order().orderId(),
                "mockguard-key-0003", "MAYBE");
        assertEquals(400, invalidOutcome.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", invalidOutcome.getBody().path("code").asText());
        assertEquals("outcome", invalidOutcome.getBody().path("details").path("field").asText());

        HttpHeaders noKeyHeaders = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null);
        ResponseEntity<JsonNode> missingKey = TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + s.order().orderId() + "/pay/mock-callback"),
                TestHttpSupport.map("outcome", "SUCCESS"), noKeyHeaders);
        assertEquals(400, missingKey.getStatusCode().value());

        ResponseEntity<JsonNode> unauthenticated = TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + s.order().orderId() + "/pay/mock-callback"),
                TestHttpSupport.map("outcome", "SUCCESS"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null));
        assertEquals(401, unauthenticated.getStatusCode().value());

        // runtime gate: property disabled -> 404 and mock_payment absent/null
        paymentProperties.setMockTriggerEnabled(false);
        try {
            ResponseEntity<JsonNode> disabled = mockCallback(user, s.order().orderId(),
                    "mockguard-key-0004", "SUCCESS");
            assertEquals(404, disabled.getStatusCode().value(), String.valueOf(disabled.getBody()));
            assertEquals("NOT_FOUND", disabled.getBody().path("code").asText());
            JsonNode detail = getOrder(user, s.order().orderId()).getBody().path("data");
            assertTrue(detail.path("payments").get(0).path("mock_payment").isNull());
            assertTrue(detail.path("latest_payment").path("mock_payment").isNull());
        } finally {
            paymentProperties.setMockTriggerEnabled(true);
        }

        // environment gate: prod -> 404 and mock_payment absent/null
        authProperties.setEnvironment("prod");
        try {
            ResponseEntity<JsonNode> prod = mockCallback(user, s.order().orderId(),
                    "mockguard-key-0005", "SUCCESS");
            assertEquals(404, prod.getStatusCode().value(), String.valueOf(prod.getBody()));
            JsonNode detail = getOrder(user, s.order().orderId()).getBody().path("data");
            assertTrue(detail.path("payments").get(0).path("mock_payment").isNull());
            JsonNode payAgain = payOrder(user, s.order().orderId(), "mockguard-pay-0002").getBody().path("data");
            assertTrue(payAgain.path("mock_payment").isNull());
        } finally {
            authProperties.setEnvironment("test");
        }

        // valid trigger after restore; then state rejects another trigger
        ResponseEntity<JsonNode> success = mockCallback(user, s.order().orderId(),
                "mockguard-key-0006", "SUCCESS");
        assertEquals(200, success.getStatusCode().value(), String.valueOf(success.getBody()));
        ResponseEntity<JsonNode> afterPaid = mockCallback(user, s.order().orderId(),
                "mockguard-key-0007", "SUCCESS");
        assertEquals(409, afterPaid.getStatusCode().value());
        assertEquals("ORDER_NOT_PAYABLE", afterPaid.getBody().path("code").asText());
    }

    @Test
    void concurrentMockTriggersWithSameKeyProcessOnce() throws Exception {
        TestUser user = newUser("mock_race");
        PaymentSetup s = setUpPayment(user, "Mock Race", 1700, 1, 10);
        payOrder(user, s.order().orderId(), "mockrace-pay-1");
        String key = "mockrace-trigger-key";
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return mockCallback(user, s.order().orderId(), key, "SUCCESS");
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
                    throw new AssertionError("Unexpected mock trigger response: "
                            + response.getStatusCode() + " " + response.getBody());
                }
            }
            assertTrue(ok >= 1);
            assertEquals("PAID", jdbcTemplate.queryForObject(
                    "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
            assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                    + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));
            assertEquals(1, count("SELECT COUNT(*) FROM processed_events"));
        } finally {
            pool.shutdownNow();
        }
    }

    private ResponseEntity<JsonNode> getOrder(TestUser user, String orderId) {
        return TestHttpSupport.get(restTemplate, url("/api/mall/orders/" + orderId),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
    }
}
