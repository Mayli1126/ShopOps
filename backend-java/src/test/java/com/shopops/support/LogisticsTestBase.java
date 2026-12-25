package com.shopops.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.logistics.config.LogisticsProperties;
import com.shopops.logistics.service.OrderAutoCompleteService;
import com.shopops.logistics.service.LogisticsStallService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Shared T10 logistics/receipt/review HTTP + D5 signed callback helpers. */
public abstract class LogisticsTestBase extends PaymentTestBase {
    protected static final String TEST_LOGISTICS_SECRET = "test-mock-logistics-secret";

    @Autowired
    protected LogisticsProperties logisticsProperties;

    @Autowired
    protected LogisticsStallService logisticsStallService;

    @Autowired
    protected OrderAutoCompleteService orderAutoCompleteService;

    @BeforeEach
    void resetLogisticsTestState() {
        logisticsProperties.setAdapter("mock");
        logisticsProperties.setMockTriggerEnabled(true);
        authProperties.setEnvironment("test");
    }

    protected TestUser newOpsUser(String storeId, String role, String prefix) {
        TestUser user = newUser(prefix);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO store_members (id, store_id, user_id, role, status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)",
                UuidV7.nextString(), storeId, user.id(), role, Timestamp.valueOf(now),
                Timestamp.valueOf(now));
        return user;
    }

    protected PaidSetup createPaidOrder(TestUser user, String prefix, long priceCents, int quantity,
                                        long onHand) {
        PaymentSetup setup = setUpPayment(user, prefix, priceCents, quantity, onHand);
        String suffix = UuidV7.nextString().substring(0, 8);
        ResponseEntity<JsonNode> pay = payOrder(user, setup.order().orderId(),
                "t10-pay-" + suffix);
        assertEquals(200, pay.getStatusCode().value(), String.valueOf(pay.getBody()));
        ResponseEntity<JsonNode> callback = mockCallback(user, setup.order().orderId(),
                "t10-pay-cb-" + suffix, "SUCCESS");
        assertEquals(200, callback.getStatusCode().value(), String.valueOf(callback.getBody()));
        assertEquals("PAID", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, setup.order().orderId()));
        return new PaidSetup(user, setup.store(), setup.category(), setup.product(), setup.order());
    }

    protected ShippedSetup createShippedOrder(TestUser user, String prefix, long priceCents,
                                              int quantity, long onHand) {
        return createShippedOrder(user, prefix, priceCents, quantity, onHand, null);
    }

    protected ShippedSetup createShippedOrder(TestUser user, String prefix, long priceCents,
                                              int quantity, long onHand, String carrier) {
        PaidSetup paid = createPaidOrder(user, prefix, priceCents, quantity, onHand);
        TestUser ops = newOpsUser(paid.store(), "STORE_ADMIN", prefix + "_ops");
        String key = "t10-ship-" + UuidV7.nextString().substring(0, 8);
        ResponseEntity<JsonNode> response = shipOrder(ops, paid.store(), paid.order().orderId(),
                key, carrier);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode data = response.getBody().path("data");
        String logisticsId = data.path("id").asText();
        String trackingNo = data.path("tracking_no").asText();
        assertNotNull(logisticsId);
        assertNotNull(trackingNo);
        return new ShippedSetup(paid, ops, logisticsId, trackingNo);
    }

    protected ResponseEntity<JsonNode> shipOrder(TestUser ops, String storeId, String orderId,
                                                 String key, String carrier) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), ops.token(), null,
                storeId);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        if (carrier != null) {
            body.put("carrier", carrier);
        }
        return TestHttpSupport.post(restTemplate,
                url("/api/ops/orders/" + orderId + "/ship"), body, headers);
    }

    protected ResponseEntity<JsonNode> triggerMockLogisticsEvent(TestUser ops, String storeId,
                                                                 String orderId, String key,
                                                                 String eventCode,
                                                                 String description) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), ops.token(), null,
                storeId);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        if (eventCode != null) {
            body.put("event_code", eventCode);
        }
        if (description != null) {
            body.put("description", description);
        }
        return TestHttpSupport.post(restTemplate,
                url("/api/ops/orders/" + orderId + "/logistics/mock-event"), body, headers);
    }

    protected ResponseEntity<JsonNode> opsGet(TestUser user, String storeId, String path) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null,
                storeId);
        return TestHttpSupport.get(restTemplate, url(path), headers);
    }

    protected ResponseEntity<JsonNode> ownerGet(TestUser user, String path) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null,
                null);
        return TestHttpSupport.get(restTemplate, url(path), headers);
    }

    protected ResponseEntity<JsonNode> confirmReceipt(TestUser user, String orderId, String key) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null,
                null);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + orderId + "/confirm-receipt"), null, headers);
    }

    protected ResponseEntity<JsonNode> createReview(TestUser user, String orderId, String key,
                                                    Map<String, Object> body) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null,
                null);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + orderId + "/reviews"), body, headers);
    }

    protected Map<String, Object> reviewBody(String orderItemId, Integer rating, String content,
                                             List<String> images) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (orderItemId != null) {
            body.put("order_item_id", orderItemId);
        }
        if (rating != null) {
            body.put("rating", rating);
        }
        if (content != null) {
            body.put("content", content);
        }
        if (images != null) {
            body.put("images", images);
        }
        return body;
    }

    protected String firstOrderItemId(String orderId) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM order_items WHERE order_id = ? ORDER BY id ASC LIMIT 1",
                String.class, orderId);
    }

    protected void setOrderConfigWithAutoComplete(String storeId, int timeoutMinutes,
                                                  int freightFlat, int freeShippingThreshold,
                                                  int callbackWindowMinutes,
                                                  int autoCompleteDays) {
        String json = "{\"payment_timeout_minutes\":" + timeoutMinutes
                + ",\"freight_flat_cents\":" + freightFlat
                + ",\"free_shipping_threshold_cents\":" + freeShippingThreshold
                + ",\"payment_callback_window_minutes\":" + callbackWindowMinutes
                + ",\"payment_pending_stuck_hours\":24"
                + ",\"order_auto_complete_days\":" + autoCompleteDays + "}";
        upsertStoreConfig(storeId, "ORDER", json);
    }

    protected void setPaymentOrderConfigWithAutoComplete(String storeId, int callbackWindowMinutes,
                                                         int autoCompleteDays) {
        setOrderConfigWithAutoComplete(storeId, 30, 1000, 9900, callbackWindowMinutes,
                autoCompleteDays);
    }

    protected void setAnomalyConfig(String storeId, int stallHours, int highDurationHours,
                                    int mediumDurationHours) {
        String json = "{\"logistics_stall_hours\":" + stallHours
                + ",\"anomaly_high_duration_hours\":" + highDurationHours
                + ",\"anomaly_medium_duration_hours\":" + mediumDurationHours + "}";
        upsertStoreConfig(storeId, "ANOMALY", json);
    }

    private void upsertStoreConfig(String storeId, String configType, String json) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO store_configs (id, store_id, config_type, config_json, version, updated_by, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, 0, NULL, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE config_json = VALUES(config_json), updated_at = VALUES(updated_at)",
                UuidV7.nextString(), storeId, configType, json, Timestamp.valueOf(now),
                Timestamp.valueOf(now));
    }

    protected void setOrderRiskLevel(String orderId, String riskLevel) {
        jdbcTemplate.update("UPDATE orders SET risk_level = ? WHERE id = ?", riskLevel, orderId);
    }

    protected void setLogisticsEventTime(String logisticsId, String eventCode, LocalDateTime time) {
        jdbcTemplate.update(
                "UPDATE logistics_events SET event_time = ? WHERE logistics_id = ? AND event_code = ?",
                Timestamp.valueOf(time), logisticsId, eventCode);
    }

    protected String insertRefund(String storeId, String orderId, String userId, String status) {
        String refundId = UuidV7.nextString();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO refunds (id, order_id, store_id, refund_type, status, reason_code, "
                        + "reason_text, amount_cents, item_refund_cents, freight_refund_cents, approval_id, "
                        + "requester_user_id, idempotency_key, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'REFUND_ONLY', ?, 'OTHER', NULL, 100, 0, 0, ?, ?, ?, 0, ?, ?)",
                refundId, orderId, storeId, status, UuidV7.nextString(), userId,
                "refund-key-" + UuidV7.nextString(), Timestamp.valueOf(now), Timestamp.valueOf(now));
        return refundId;
    }

    protected void updateOrderDeliveredAt(String orderId, LocalDateTime deliveredAt) {
        jdbcTemplate.update("UPDATE orders SET delivered_at = ? WHERE id = ?",
                deliveredAt == null ? null : Timestamp.valueOf(deliveredAt), orderId);
    }

    protected SignedCallback logisticsCallback(String callbackId, String eventType, String trackingNo,
                                               Instant eventTime, String description) {
        return logisticsCallback(callbackId, eventType, trackingNo, eventTime, description,
                String.valueOf(Instant.now().getEpochSecond()));
    }

    protected SignedCallback logisticsCallback(String callbackId, String eventType, String trackingNo,
                                               Instant eventTime, String description,
                                               String timestamp) {
        Map<String, Object> envelope = logisticsEnvelope(callbackId, eventType, trackingNo,
                eventTime, description);
        return signLogisticsEnvelope(callbackId, timestamp, envelope);
    }

    protected Map<String, Object> logisticsEnvelope(String callbackId, String eventType,
                                                    String trackingNo, Instant eventTime,
                                                    String description) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("event_id", callbackId);
        envelope.put("event_type", eventType);
        envelope.put("occurred_at", eventTime.toString());
        envelope.put("provider", "mock");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tracking_no", trackingNo);
        payload.put("event_time", eventTime.toString());
        if (description != null) {
            payload.put("description", description);
        }
        envelope.put("payload", payload);
        return envelope;
    }

    protected SignedCallback signLogisticsEnvelope(String callbackId, String timestamp,
                                                   Map<String, Object> envelope) {
        String raw;
        try {
            raw = objectMapper.writeValueAsString(envelope);
        } catch (JsonProcessingException ex) {
            throw new AssertionError(ex);
        }
        return new SignedCallback(callbackId, timestamp, raw,
                signLogistics(timestamp, callbackId, raw));
    }

    protected String signLogistics(String timestamp, String callbackId, String rawBody) {
        return hmacHex(TEST_LOGISTICS_SECRET, timestamp + "." + callbackId + "." + rawBody);
    }

    protected ResponseEntity<JsonNode> sendLogisticsCallback(SignedCallback callback) {
        return sendLogisticsCallbackRaw("mock", callback.callbackId(), callback.timestamp(),
                callback.rawBody() == null ? new byte[0]
                        : callback.rawBody().getBytes(StandardCharsets.UTF_8),
                callback.signature());
    }

    protected ResponseEntity<JsonNode> sendLogisticsCallbackRaw(String provider, String callbackId,
                                                                String timestamp, byte[] rawBody,
                                                                String signature) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null);
        headers.set("Content-Type", "application/json");
        if (callbackId != null) {
            headers.set("X-Callback-Id", callbackId);
        }
        if (timestamp != null) {
            headers.set("X-Callback-Timestamp", timestamp);
        }
        if (signature != null) {
            headers.set("X-Callback-Signature", signature);
        }
        return TestHttpSupport.post(restTemplate,
                url("/api/callbacks/logistics/" + provider), rawBody, headers);
    }

    protected ResponseEntity<JsonNode> deliverViaCallback(ShippedSetup shipped, Instant eventTime) {
        SignedCallback callback = logisticsCallback("t10-deliver-" + UuidV7.nextString(),
                "logistics.delivered", shipped.trackingNo(), eventTime, null);
        return sendLogisticsCallback(callback);
    }

    protected record PaidSetup(TestUser user, String store, String category, ProductSku product,
                               OrderFixture order) {
    }

    protected record ShippedSetup(PaidSetup paid, TestUser ops, String logisticsId,
                                  String trackingNo) {
        public String store() {
            return paid.store();
        }

        public TestUser user() {
            return paid.user();
        }

        public OrderFixture order() {
            return paid.order();
        }

        public ProductSku product() {
            return paid.product();
        }
    }
}
