package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.trace.TraceContextHolder;
import com.shopops.logistics.service.LogisticsCallbackProcessor;
import com.shopops.payment.dto.PaymentCallbackAck;
import com.shopops.payment.service.PaymentCallbackProcessor;
import com.shopops.support.LogisticsTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T26 callback and background-scanner trace coverage using real signed payment/logistics callbacks.
 */
class TraceCallbackScannerIT extends LogisticsTestBase {
    private static final Pattern VALID_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    @Autowired
    private PaymentCallbackProcessor paymentCallbackProcessor;

    @Autowired
    private LogisticsCallbackProcessor logisticsCallbackProcessor;

    @Test
    void paymentCallbackPropagatesHttpTraceAndGeneratesTraceWithoutHttpContext() {
        TestUser user = newUser("t26_pay_buyer");
        PaymentSetup setup = setUpPayment(user, "t26_pay", 1000, 1, 10);
        String orderId = setup.order().orderId();
        ResponseEntity<JsonNode> pay = payOrder(user, orderId, "t26-pay-key-0001");
        assertEquals(200, pay.getStatusCode().value(), String.valueOf(pay.getBody()));

        String callbackId = "t26-pay-cb-" + UuidV7.nextString();
        SignedCallback callback = signedCallback(callbackId, "payment.succeeded",
                callbackPayload(setup.order(), 1, setup.order().payableCents()), Instant.now());
        String traceId = "trace-t26-payment-callback";
        String requestId = "req-t26-payment-callback";
        ResponseEntity<JsonNode> response = sendPaymentCallbackWithHeaders(callback, traceId, requestId);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertEquals("OK", response.getBody().path("code").asText());
        assertEquals("PROCESSED", response.getBody().path("data").path("outcome").asText());
        assertEnvelopeTrace(response, traceId, requestId);
        assertEquals("PAID", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, orderId));

        Map<String, Object> paymentAudit = jdbcTemplate.queryForMap(
                "SELECT trace_id, before_json, after_json FROM audit_logs WHERE store_id = ? "
                        + "AND action = 'PAYMENT_SUCCEEDED' ORDER BY created_at DESC LIMIT 1",
                setup.store());
        Map<String, Object> orderAudit = jdbcTemplate.queryForMap(
                "SELECT trace_id, before_json, after_json FROM audit_logs WHERE store_id = ? "
                        + "AND action = 'ORDER_PAID' AND biz_id = ? ORDER BY created_at DESC LIMIT 1",
                setup.store(), orderId);
        assertEquals(traceId, paymentAudit.get("trace_id"));
        assertEquals(traceId, orderAudit.get("trace_id"));
        Map<String, Object> paidOutbox = jdbcTemplate.queryForMap(
                "SELECT trace_id, payload_json FROM outbox_events WHERE store_id = ? "
                        + "AND aggregate_id = ? AND event_type = 'order.paid'", setup.store(), orderId);
        Map<String, Object> callbackOutbox = jdbcTemplate.queryForMap(
                "SELECT trace_id, payload_json FROM outbox_events WHERE store_id = ? "
                        + "AND event_type = 'payment.callback.processed' ORDER BY created_at DESC LIMIT 1",
                setup.store());
        assertEquals(traceId, paidOutbox.get("trace_id"));
        assertEquals(traceId, callbackOutbox.get("trace_id"));
        String combined = String.join("\n", response.getBody().toString(),
                String.valueOf(paymentAudit), String.valueOf(orderAudit),
                String.valueOf(paidOutbox), String.valueOf(callbackOutbox));
        assertFalse(combined.contains(callback.signature()));
        assertFalse(combined.contains(TEST_MOCK_SECRET));
        assertFalse(combined.contains(callback.rawBody()));
        assertFalse(combined.contains("13800138000"));
        assertFalse(combined.contains("支付测试地址"));

        // Direct processor invocation has no HTTP filter context: it must generate and record trace.
        TestUser directUser = newUser("t26_pay_direct_buyer");
        PaymentSetup directSetup = setUpPayment(directUser, "t26_pay_direct", 1000, 1, 10);
        String directOrderId = directSetup.order().orderId();
        ResponseEntity<JsonNode> directPay = payOrder(directUser, directOrderId,
                "t26-pay-direct-key-0001");
        assertEquals(200, directPay.getStatusCode().value(), String.valueOf(directPay.getBody()));
        SignedCallback directCallback = signedCallback("t26-pay-direct-cb-" + UuidV7.nextString(),
                "payment.succeeded", callbackPayload(directSetup.order(), 1,
                        directSetup.order().payableCents()), Instant.now());
        assertNull(MDC.get("trace_id"));
        PaymentCallbackAck directAck = paymentCallbackProcessor.handle("mock",
                directCallback.callbackId(), directCallback.timestamp(), directCallback.signature(),
                directCallback.rawBody().getBytes(StandardCharsets.UTF_8),
                LocalDateTime.now(ZoneOffset.UTC));
        assertTrue(directAck.received());
        assertEquals("PROCESSED", directAck.outcome());
        Map<String, Object> directOutbox = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM outbox_events WHERE store_id = ? AND aggregate_id = ? "
                        + "AND event_type = 'order.paid'", directSetup.store(), directOrderId);
        Map<String, Object> directAudit = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM audit_logs WHERE store_id = ? AND action = 'ORDER_PAID' "
                        + "AND biz_id = ?", directSetup.store(), directOrderId);
        String directTrace = String.valueOf(directOutbox.get("trace_id"));
        assertValidId(directTrace);
        assertTrue(directTrace.startsWith("callback-payment-"), directTrace);
        assertEquals(directTrace, directAudit.get("trace_id"));
        assertNull(MDC.get("trace_id"));
        assertNull(MDC.get("request_id"));
        assertTrue(TraceContextHolder.current().isEmpty());
    }

    @Test
    void logisticsCallbackPropagatesHttpTraceAndGeneratesTraceWithoutHttpContext() {
        TestUser user = newUser("t26_log_buyer");
        ShippedSetup shipped = createShippedOrder(user, "t26_log", 1000, 1, 10);
        String callbackId = "t26-log-cb-" + UuidV7.nextString();
        SignedCallback callback = logisticsCallback(callbackId, "logistics.delivered",
                shipped.trackingNo(), Instant.now(), "送达 13800138000 alice@example.com");
        String traceId = "trace-t26-logistics-callback";
        String requestId = "req-t26-logistics-callback";
        ResponseEntity<JsonNode> response = sendLogisticsCallbackWithHeaders(callback, traceId,
                requestId);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertEquals("PROCESSED", response.getBody().path("data").path("outcome").asText());
        assertEnvelopeTrace(response, traceId, requestId);
        assertEquals("DELIVERED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class,
                shipped.order().orderId()));

        Map<String, Object> deliveredOutbox = jdbcTemplate.queryForMap(
                "SELECT trace_id, payload_json FROM outbox_events WHERE store_id = ? "
                        + "AND aggregate_id = ? AND event_type = 'order.delivered'",
                shipped.store(), shipped.order().orderId());
        Map<String, Object> orderAudit = jdbcTemplate.queryForMap(
                "SELECT trace_id, before_json, after_json FROM audit_logs WHERE store_id = ? "
                        + "AND action = 'ORDER_DELIVERED' AND biz_id = ? ORDER BY created_at DESC LIMIT 1",
                shipped.store(), shipped.order().orderId());
        assertEquals(traceId, deliveredOutbox.get("trace_id"));
        assertEquals(traceId, orderAudit.get("trace_id"));
        assertTrue(count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                        + "AND action = 'LOGISTICS_UPDATED' AND trace_id = ?",
                shipped.store(), traceId) >= 1);
        assertTrue(count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                        + "AND event_type = 'logistics.updated' AND trace_id = ?",
                shipped.store(), traceId) >= 1);
        String combined = String.join("\n", response.getBody().toString(),
                String.valueOf(deliveredOutbox), String.valueOf(orderAudit));
        assertFalse(combined.contains(callback.signature()));
        assertFalse(combined.contains(TEST_LOGISTICS_SECRET));
        assertFalse(combined.contains(callback.rawBody()));
        assertFalse(combined.contains("13800138000"));
        assertFalse(combined.contains("alice@example.com"));
        String description = jdbcTemplate.queryForObject(
                "SELECT description FROM logistics_events WHERE external_event_id = ?",
                String.class, callbackId);
        assertFalse(String.valueOf(description).contains("13800138000"));
        assertFalse(String.valueOf(description).contains("alice@example.com"));

        TestUser directUser = newUser("t26_log_direct_buyer");
        ShippedSetup directShipped = createShippedOrder(directUser, "t26_log_direct",
                1000, 1, 10);
        SignedCallback directCallback = logisticsCallback("t26-log-direct-cb-" + UuidV7.nextString(),
                "logistics.delivered", directShipped.trackingNo(), Instant.now(), null);
        assertNull(MDC.get("trace_id"));
        var directAck = logisticsCallbackProcessor.handle("mock", directCallback.callbackId(),
                directCallback.timestamp(), directCallback.signature(),
                directCallback.rawBody().getBytes(StandardCharsets.UTF_8),
                LocalDateTime.now(ZoneOffset.UTC));
        assertEquals("PROCESSED", directAck.outcome());
        Map<String, Object> directOutbox = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM outbox_events WHERE store_id = ? AND aggregate_id = ? "
                        + "AND event_type = 'order.delivered'",
                directShipped.store(), directShipped.order().orderId());
        Map<String, Object> directAudit = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM audit_logs WHERE store_id = ? AND action = 'ORDER_DELIVERED' "
                        + "AND biz_id = ?", directShipped.store(), directShipped.order().orderId());
        String directTrace = String.valueOf(directOutbox.get("trace_id"));
        assertValidId(directTrace);
        assertTrue(directTrace.startsWith("callback-logistics-"), directTrace);
        assertEquals(directTrace, directAudit.get("trace_id"));
        assertNull(MDC.get("trace_id"));
        assertNull(MDC.get("request_id"));
        assertTrue(TraceContextHolder.current().isEmpty());
    }

    @Test
    void timeoutAndStuckPaymentScannersRecordGeneratedTraceWithoutHttpContext() {
        TestUser user = newUser("t26_scan_buyer");
        PaymentSetup timeoutSetup = setUpPayment(user, "t26_scan_timeout", 1000, 1, 10);
        String timeoutOrder = timeoutSetup.order().orderId();
        setOrderDeadlinePast(timeoutOrder);
        assertNull(MDC.get("trace_id"));
        assertTrue(orderTimeoutService.scanExpiredOrders(LocalDateTime.now(ZoneOffset.UTC)) >= 1);
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, timeoutOrder));
        Map<String, Object> cancelledOutbox = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM outbox_events WHERE store_id = ? AND aggregate_id = ? "
                        + "AND event_type = 'order.cancelled'", timeoutSetup.store(), timeoutOrder);
        Map<String, Object> cancelledAudit = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM audit_logs WHERE store_id = ? AND action = 'ORDER_CANCELLED' "
                        + "AND biz_id = ?", timeoutSetup.store(), timeoutOrder);
        String timeoutTrace = String.valueOf(cancelledOutbox.get("trace_id"));
        assertValidId(timeoutTrace);
        assertTrue(timeoutTrace.startsWith("sched-order-timeout-"), timeoutTrace);
        assertEquals(timeoutTrace, cancelledAudit.get("trace_id"));
        assertNull(MDC.get("trace_id"));
        assertNull(MDC.get("request_id"));
        assertTrue(TraceContextHolder.current().isEmpty());

        PaymentSetup stuckSetup = setUpPayment(user, "t26_scan_stuck", 1000, 1, 10);
        String stuckOrder = stuckSetup.order().orderId();
        ResponseEntity<JsonNode> paid = payOrder(user, stuckOrder, "t26-stuck-pay-key-0001");
        assertEquals(200, paid.getStatusCode().value(), String.valueOf(paid.getBody()));
        setPaymentCreatedAtPast(stuckOrder, 48);
        assertTrue(paymentStuckService.scanStuckPendingPayments(
                LocalDateTime.now(ZoneOffset.UTC)) >= 1);
        Map<String, Object> stuckAudit = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM audit_logs WHERE store_id = ? "
                        + "AND action = 'PAYMENT_EXCEPTION_RECORDED' AND biz_id = ? "
                        + "ORDER BY created_at DESC LIMIT 1", stuckSetup.store(), stuckOrder);
        String stuckTrace = String.valueOf(stuckAudit.get("trace_id"));
        assertValidId(stuckTrace);
        assertTrue(stuckTrace.startsWith("sched-payment-stuck-"), stuckTrace);
        assertNull(MDC.get("trace_id"));
        assertNull(MDC.get("request_id"));
        assertTrue(TraceContextHolder.current().isEmpty());
    }

    @Test
    void stallAndAutoCompleteScannersRecordGeneratedTraceWithoutHttpContext() {
        TestUser stallUser = newUser("t26_stall_buyer");
        ShippedSetup stalled = createShippedOrder(stallUser, "t26_scan_stall", 1000, 1, 10);
        setAnomalyConfig(stalled.store(), 2, 10, 5);
        setLogisticsEventTime(stalled.logisticsId(), "CREATED",
                LocalDateTime.now(ZoneOffset.UTC).minusHours(5));
        assertNull(MDC.get("trace_id"));
        assertTrue(logisticsStallService.scanStalledLogistics(
                LocalDateTime.now(ZoneOffset.UTC)) >= 1);
        assertEquals("STALLED", jdbcTemplate.queryForObject(
                "SELECT status FROM logistics WHERE id = ?", String.class, stalled.logisticsId()));
        Map<String, Object> stallOutbox = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM outbox_events WHERE store_id = ? AND aggregate_id = ? "
                        + "AND event_type = 'logistics.updated' AND "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.status')) = 'STALLED'",
                stalled.store(), stalled.logisticsId());
        String stallTrace = String.valueOf(stallOutbox.get("trace_id"));
        assertValidId(stallTrace);
        assertTrue(stallTrace.startsWith("sched-logistics-stall-"), stallTrace);
        assertTrue(count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                        + "AND action = 'LOGISTICS_UPDATED' AND trace_id = ?",
                stalled.store(), stallTrace) >= 1);
        assertTrue(count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                        + "AND action = 'LOGISTICS_STALLED' AND trace_id = ?",
                stalled.store(), stallTrace) >= 1);
        assertNull(MDC.get("trace_id"));
        assertNull(MDC.get("request_id"));
        assertTrue(TraceContextHolder.current().isEmpty());

        TestUser completeUser = newUser("t26_complete_buyer");
        ShippedSetup delivered = createShippedOrder(completeUser, "t26_scan_complete",
                1000, 1, 10);
        ResponseEntity<JsonNode> deliveredCallback = deliverViaCallback(delivered, Instant.now());
        assertEquals(200, deliveredCallback.getStatusCode().value(),
                String.valueOf(deliveredCallback.getBody()));
        setOrderConfigWithAutoComplete(delivered.store(), 30, 1000, 9900, 5, 1);
        updateOrderDeliveredAt(delivered.order().orderId(),
                LocalDateTime.now(ZoneOffset.UTC).minusDays(2));
        assertTrue(orderAutoCompleteService.scanAutoCompleteOrders(
                LocalDateTime.now(ZoneOffset.UTC)) >= 1);
        assertEquals("COMPLETED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class,
                delivered.order().orderId()));
        Map<String, Object> completedOutbox = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM outbox_events WHERE store_id = ? AND aggregate_id = ? "
                        + "AND event_type = 'order.completed'",
                delivered.store(), delivered.order().orderId());
        Map<String, Object> completedAudit = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM audit_logs WHERE store_id = ? AND action = 'ORDER_COMPLETED' "
                        + "AND biz_id = ?", delivered.store(), delivered.order().orderId());
        String completeTrace = String.valueOf(completedOutbox.get("trace_id"));
        assertValidId(completeTrace);
        assertTrue(completeTrace.startsWith("sched-order-auto-complete-"), completeTrace);
        assertEquals(completeTrace, completedAudit.get("trace_id"));
        assertNull(MDC.get("trace_id"));
        assertNull(MDC.get("request_id"));
        assertTrue(TraceContextHolder.current().isEmpty());
    }

    private ResponseEntity<JsonNode> sendPaymentCallbackWithHeaders(SignedCallback callback,
                                                                    String traceId,
                                                                    String requestId) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null);
        headers.set("Content-Type", "application/json");
        headers.set("X-Callback-Id", callback.callbackId());
        headers.set("X-Callback-Timestamp", callback.timestamp());
        headers.set("X-Callback-Signature", callback.signature());
        headers.set("X-Trace-Id", traceId);
        headers.set("X-Request-Id", requestId);
        return TestHttpSupport.post(restTemplate, url("/api/callbacks/payments/mock"),
                callback.rawBody().getBytes(StandardCharsets.UTF_8), headers);
    }

    private ResponseEntity<JsonNode> sendLogisticsCallbackWithHeaders(SignedCallback callback,
                                                                      String traceId,
                                                                      String requestId) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null);
        headers.set("Content-Type", "application/json");
        headers.set("X-Callback-Id", callback.callbackId());
        headers.set("X-Callback-Timestamp", callback.timestamp());
        headers.set("X-Callback-Signature", callback.signature());
        headers.set("X-Trace-Id", traceId);
        headers.set("X-Request-Id", requestId);
        return TestHttpSupport.post(restTemplate, url("/api/callbacks/logistics/mock"),
                callback.rawBody().getBytes(StandardCharsets.UTF_8), headers);
    }

    private static void assertEnvelopeTrace(ResponseEntity<JsonNode> response, String traceId,
                                            String requestId) {
        assertNotNull(response.getBody());
        assertEquals(traceId, response.getBody().path("trace_id").asText());
        assertEquals(requestId, response.getBody().path("request_id").asText());
        assertEquals(traceId, response.getHeaders().getFirst("X-Trace-Id"));
        assertEquals(requestId, response.getHeaders().getFirst("X-Request-Id"));
    }

    private static void assertValidId(String value) {
        assertNotNull(value);
        assertTrue(VALID_ID.matcher(value).matches(), "invalid trace id: " + value);
    }
}
