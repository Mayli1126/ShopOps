package com.shopops.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.config.AuthProperties;
import com.shopops.common.id.UuidV7;
import com.shopops.order.service.OrderTimeoutService;
import com.shopops.payment.config.PaymentProperties;
import com.shopops.payment.service.PaymentStuckService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Shared T09 payment/callback helpers: signed D5 callbacks, pay/mock-trigger HTTP, config. */
public abstract class PaymentTestBase extends OrderTestBase {
    protected static final String TEST_MOCK_SECRET = "test-mock-payment-secret";

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    protected OrderTimeoutService orderTimeoutService;

    @Autowired
    protected PaymentStuckService paymentStuckService;

    @Autowired
    protected PaymentProperties paymentProperties;

    @Autowired
    protected AuthProperties authProperties;

    @BeforeEach
    void resetPaymentTestState() {
        paymentProperties.setMockTriggerEnabled(true);
        authProperties.setEnvironment("test");
    }

    protected PaymentSetup setUpPayment(TestUser user, String prefix, long priceCents, int quantity,
                                        long onHand) {
        String store = newStore(prefix + " Store");
        String category = newCategory(prefix + " Category");
        setPaymentOrderConfig(store, 30, 1000, 9900, 5, 24);
        ProductSku product = newOnlineProduct(store, category, prefix + " Product", priceCents, onHand);
        OrderFixture order = createOrder(user, store, product, quantity);
        return new PaymentSetup(store, category, product, order);
    }

    protected OrderFixture createOrder(TestUser user, String store, ProductSku product, int quantity) {
        String addressId = insertAddress(user.id(), "收件人", "13800138000", "支付测试地址");
        addCartItemDirect(user.id(), store, product.skuId(), quantity);
        String key = "t09-order-key-" + UuidV7.nextString().substring(0, 8);
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null);
        headers.set("Idempotency-Key", key);
        ResponseEntity<JsonNode> response = TestHttpSupport.post(restTemplate, url("/api/mall/orders"),
                TestHttpSupport.map("store_id", store, "address_id", addressId), headers);
        assertEquals(201, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode data = response.getBody().path("data");
        return new OrderFixture(data.path("id").asText(), addressId, data.path("payable_cents").asLong());
    }

    protected ResponseEntity<JsonNode> payOrder(TestUser user, String orderId, String key) {
        return payOrder(user, orderId, key, null);
    }

    protected ResponseEntity<JsonNode> payOrder(TestUser user, String orderId, String key,
                                                Map<String, Object> body) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null);
        headers.set("Idempotency-Key", key);
        return TestHttpSupport.post(restTemplate, url("/api/mall/orders/" + orderId + "/pay"),
                body == null ? Map.of() : body, headers);
    }

    protected ResponseEntity<JsonNode> cancelOrder(TestUser user, String orderId, String key) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null);
        headers.set("Idempotency-Key", key);
        return TestHttpSupport.post(restTemplate, url("/api/mall/orders/" + orderId + "/cancel"),
                TestHttpSupport.map("reason", "取消"), headers);
    }

    protected ResponseEntity<JsonNode> mockCallback(TestUser user, String orderId, String key,
                                                    String outcome) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null);
        headers.set("Idempotency-Key", key);
        return TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + orderId + "/pay/mock-callback"),
                TestHttpSupport.map("outcome", outcome), headers);
    }

    protected Map<String, Object> callbackPayload(OrderFixture order, int attemptNo, long amountCents) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("order_id", order.orderId());
        payload.put("attempt_no", attemptNo);
        payload.put("amount_cents", amountCents);
        return payload;
    }

    protected SignedCallback signedCallback(String callbackId, String eventType,
                                             Map<String, Object> payload, Instant timestamp) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("event_id", callbackId);
        envelope.put("event_type", eventType);
        envelope.put("occurred_at", timestamp.toString());
        envelope.put("provider", "mock");
        envelope.put("payload", payload);
        return signEnvelope(callbackId, timestamp.getEpochSecond(), envelope);
    }

    protected SignedCallback signEnvelope(String callbackId, long timestampEpochSeconds,
                                          Map<String, Object> envelope) {
        String raw;
        try {
            raw = objectMapper.writeValueAsString(envelope);
        } catch (JsonProcessingException ex) {
            throw new AssertionError(ex);
        }
        String timestamp = String.valueOf(timestampEpochSeconds);
        String signature = hmacHex(TEST_MOCK_SECRET, timestamp + "." + callbackId + "." + raw);
        return new SignedCallback(callbackId, timestamp, raw, signature);
    }

    protected ResponseEntity<JsonNode> sendCallback(SignedCallback callback) {
        return sendCallback("mock", callback);
    }

    protected ResponseEntity<JsonNode> sendCallback(String provider, SignedCallback callback) {
        return sendCallback(provider, callback.callbackId(), callback.timestamp(),
                callback.rawBody(), callback.signature());
    }

    protected ResponseEntity<JsonNode> sendCallback(String provider, String callbackId,
                                                    String timestamp, String rawBody, String signature) {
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
        return TestHttpSupport.post(restTemplate, url("/api/callbacks/payments/" + provider),
                rawBody == null ? new byte[0] : rawBody.getBytes(StandardCharsets.UTF_8), headers);
    }

    protected ResponseEntity<JsonNode> sendCallbackRawBody(String provider, String callbackId,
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
        return TestHttpSupport.post(restTemplate, url("/api/callbacks/payments/" + provider),
                rawBody, headers);
    }

    protected static String hmacHex(String secret, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    protected void setPaymentOrderConfig(String storeId, int timeoutMinutes, int freightFlat,
                                         int freeShippingThreshold, int callbackWindowMinutes,
                                         int pendingStuckHours) {
        String json = "{\"payment_timeout_minutes\":" + timeoutMinutes
                + ",\"freight_flat_cents\":" + freightFlat
                + ",\"free_shipping_threshold_cents\":" + freeShippingThreshold
                + ",\"payment_callback_window_minutes\":" + callbackWindowMinutes
                + ",\"payment_pending_stuck_hours\":" + pendingStuckHours + "}";
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO store_configs (id, store_id, config_type, config_json, version, updated_by, "
                        + "created_at, updated_at) VALUES (?, ?, 'ORDER', ?, 0, NULL, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE config_json = VALUES(config_json), updated_at = VALUES(updated_at)",
                UuidV7.nextString(), storeId, json, Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    protected void setOrderDeadlinePast(String orderId) {
        jdbcTemplate.update("UPDATE orders SET payment_deadline_at = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1)), orderId);
    }

    protected void setPaymentCreatedAtPast(String orderId, int hoursAgo) {
        jdbcTemplate.update("UPDATE payments SET created_at = ? WHERE order_id = ?",
                Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).minusHours(hoursAgo)), orderId);
    }

    protected int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    protected Map<String, Object> paymentRow(String orderId) {
        return jdbcTemplate.queryForMap("SELECT * FROM payments WHERE order_id = ?", orderId);
    }

    protected record OrderFixture(String orderId, String addressId, long payableCents) {
    }

    protected record PaymentSetup(String store, String category, ProductSku product,
                                  OrderFixture order) {
    }

    protected record SignedCallback(String callbackId, String timestamp, String rawBody,
                                    String signature) {
    }
}
