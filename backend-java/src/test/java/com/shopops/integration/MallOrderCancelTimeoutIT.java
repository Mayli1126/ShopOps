package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.order.service.OrderTimeoutService;
import com.shopops.support.OrderTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MallOrderCancelTimeoutIT extends OrderTestBase {
    @Autowired
    private OrderTimeoutService orderTimeoutService;

    @Test
    void cancelReleasesReservationIdempotentlyAndAddressUpdateBoundaries() {
        TestUser user = newUser("cancel_user");
        String store = newStore("Cancel Store");
        String category = newCategory("Cancel Category");
        setOrderConfig(store, 5, 1000, 9900);
        ProductSku product = newOnlineProduct(store, category, "Cancel Product", 1000, 5);
        String address1 = insertAddress(user.id(), "Cancel Receiver", "13800138010", "cancel address 1");
        String address2 = insertAddress(user.id(), "Cancel Receiver2", "13800138011", "cancel address 2");
        String orderId = createPendingOrder(user, store, product.skuId(), address1, 2,
                "cancel-create-" + user.id().substring(0, 8));
        assertEquals(2L, reserved(product.skuId()));

        HttpHeaders cancelHeaders = headersWithKey(user, "cancel-key-" + user.id().substring(0, 8));
        ResponseEntity<JsonNode> cancelled = TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + orderId + "/cancel"),
                TestHttpSupport.map("reason", "不想要了"), cancelHeaders);
        assertEquals(200, cancelled.getStatusCode().value(), String.valueOf(cancelled.getBody()));
        JsonNode cancelledOrder = cancelled.getBody().path("data");
        assertEquals("CANCELLED", cancelledOrder.path("status").asText());
        assertEquals("不想要了", cancelledOrder.path("cancel_reason").asText());
        assertFalse(cancelledOrder.path("cancelled_at").asText().isBlank());
        assertEquals(1, cancelledOrder.path("version").asInt());
        assertEquals(0L, reserved(product.skuId()));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND change_type = 'ORDER_RELEASE' AND biz_id = ?", store, orderId));
        Map<String, Object> releaseLog = jdbcTemplate.queryForMap(
                "SELECT delta_on_hand, delta_reserved, delta_locked, biz_type, source FROM inventory_logs "
                        + "WHERE store_id = ? AND change_type = 'ORDER_RELEASE' AND biz_id = ?",
                store, orderId);
        assertEquals(0L, ((Number) releaseLog.get("delta_on_hand")).longValue());
        assertEquals(-2L, ((Number) releaseLog.get("delta_reserved")).longValue());
        assertEquals(0L, ((Number) releaseLog.get("delta_locked")).longValue());
        assertEquals("ORDER", releaseLog.get("biz_type"));
        assertEquals("MALL_CANCEL", releaseLog.get("source"));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.cancelled' AND aggregate_id = ?", store, orderId));
        JsonNode cancelPayload = parseJson(String.valueOf(jdbcTemplate.queryForObject(
                "SELECT payload_json FROM outbox_events WHERE aggregate_id = ? AND event_type = 'order.cancelled'",
                String.class, orderId)));
        assertEquals(orderId, cancelPayload.path("order_id").asText());
        assertEquals("不想要了", cancelPayload.path("cancel_reason").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ORDER_CANCELLED' AND biz_id = ?", store, orderId));

        // Same key replay: no extra release/outbox.
        ResponseEntity<JsonNode> replay = TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + orderId + "/cancel"),
                TestHttpSupport.map("reason", "不想要了"), cancelHeaders);
        assertEquals(200, replay.getStatusCode().value());
        assertEquals(orderId, replay.getBody().path("data").path("id").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND change_type = 'ORDER_RELEASE' AND biz_id = ?", store, orderId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.cancelled' AND aggregate_id = ?", store, orderId));

        // Different key on already CANCELLED order is idempotent 200.
        HttpHeaders otherCancelHeaders = headersWithKey(user, "cancel-other-" + user.id().substring(0, 8));
        ResponseEntity<JsonNode> cancelAgain = TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + orderId + "/cancel"),
                TestHttpSupport.map("reason", "再次取消"), otherCancelHeaders);
        assertEquals(200, cancelAgain.getStatusCode().value());
        assertEquals("CANCELLED", cancelAgain.getBody().path("data").path("status").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND change_type = 'ORDER_RELEASE' AND biz_id = ?", store, orderId));

        // Same key with different reason -> conflict.
        ResponseEntity<JsonNode> conflict = TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + orderId + "/cancel"),
                TestHttpSupport.map("reason", "原因不同"), cancelHeaders);
        assertEquals(409, conflict.getStatusCode().value());
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.getBody().path("code").asText());

        ResponseEntity<JsonNode> missingKey = TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + orderId + "/cancel"), TestHttpSupport.map("reason", "x"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(400, missingKey.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", missingKey.getBody().path("code").asText());

        TestUser other = newUser("cancel_other");
        assertEquals(404, TestHttpSupport.post(restTemplate, url("/api/mall/orders/" + orderId + "/cancel"),
                TestHttpSupport.map(), headersWithKey(other, "other-cancel-" + other.id().substring(0, 8)))
                .getStatusCode().value());
        assertEquals(404, TestHttpSupport.post(restTemplate, url("/api/mall/orders/not-a-uuid/cancel"),
                TestHttpSupport.map(), headersWithKey(user, "bad-cancel-" + user.id().substring(0, 8)))
                .getStatusCode().value());

        // Address update allowed for PENDING_PAYMENT and PAID, not after shipment.
        String addressOrderId = createPendingOrder(user, store, product.skuId(), address1, 1,
                "address-order-" + user.id().substring(0, 8));
        ResponseEntity<JsonNode> patchedAddress = TestHttpSupport.patch(restTemplate,
                url("/api/mall/orders/" + addressOrderId + "/address"),
                TestHttpSupport.map("address_id", address2),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(200, patchedAddress.getStatusCode().value(), String.valueOf(patchedAddress.getBody()));
        assertEquals("cancel address 2",
                patchedAddress.getBody().path("data").path("shipping_address_json").path("detail").asText());
        assertEquals(1, patchedAddress.getBody().path("data").path("version").asInt());
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ORDER_ADDRESS_UPDATED' AND biz_id = ?", store, addressOrderId));
        String auditPayload = String.valueOf(jdbcTemplate.queryForObject(
                "SELECT CONCAT(before_json, after_json) FROM audit_logs WHERE store_id = ? "
                        + "AND action = 'ORDER_ADDRESS_UPDATED' AND biz_id = ?", String.class,
                store, addressOrderId));
        assertFalse(auditPayload.contains("13800138010"));
        assertFalse(auditPayload.contains("13800138011"));
        assertFalse(auditPayload.contains("cancel address 1"));
        assertFalse(auditPayload.contains("cancel address 2"));

        jdbcTemplate.update("UPDATE orders SET status = 'PAID', paid_at = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC)), addressOrderId);
        ResponseEntity<JsonNode> paidAddress = TestHttpSupport.patch(restTemplate,
                url("/api/mall/orders/" + addressOrderId + "/address"),
                TestHttpSupport.map("address_id", address1),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(200, paidAddress.getStatusCode().value());
        jdbcTemplate.update("UPDATE orders SET status = 'SHIPPED', shipped_at = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC)), addressOrderId);
        ResponseEntity<JsonNode> shippedAddress = TestHttpSupport.patch(restTemplate,
                url("/api/mall/orders/" + addressOrderId + "/address"),
                TestHttpSupport.map("address_id", address2),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(409, shippedAddress.getStatusCode().value());
        assertEquals("ADDRESS_NOT_CHANGEABLE", shippedAddress.getBody().path("code").asText());
        assertEquals(404, TestHttpSupport.patch(restTemplate,
                url("/api/mall/orders/" + addressOrderId + "/address"),
                TestHttpSupport.map("address_id", address2),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), other.token(), null, null))
                .getStatusCode().value());

        // PAID order cannot be cancelled by its owner.
        HttpHeaders paidCancel = headersWithKey(user, "paid-cancel-" + user.id().substring(0, 8));
        ResponseEntity<JsonNode> paidCancelResp = TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + addressOrderId + "/cancel"), TestHttpSupport.map(), paidCancel);
        assertEquals(409, paidCancelResp.getStatusCode().value());
        assertEquals("ORDER_NOT_CANCELLABLE", paidCancelResp.getBody().path("code").asText());
    }

    @Test
    void timeoutScanCancelsExpiredOrdersAndIsIdempotent() {
        TestUser user1 = newUser("timeout_user1");
        TestUser user2 = newUser("timeout_user2");
        String store = newStore("Timeout Store");
        String category = newCategory("Timeout Category");
        setOrderConfig(store, 1, 1000, 9900);
        ProductSku product = newOnlineProduct(store, category, "Timeout Product", 1000, 10);
        String addr1 = insertAddress(user1.id(), "Timeout One", "13800138020", "timeout addr 1");
        String addr2 = insertAddress(user2.id(), "Timeout Two", "13800138021", "timeout addr 2");
        String expiredOrder = createPendingOrder(user1, store, product.skuId(), addr1, 2,
                "timeout-order1-" + user1.id().substring(0, 8));
        String liveOrder = createPendingOrder(user2, store, product.skuId(), addr2, 1,
                "timeout-order2-" + user2.id().substring(0, 8));
        Long timeoutSeconds = jdbcTemplate.queryForObject(
                "SELECT TIMESTAMPDIFF(SECOND, created_at, payment_deadline_at) FROM orders WHERE id = ?",
                Long.class, expiredOrder);
        assertEquals(60L, timeoutSeconds);
        assertEquals(3L, reserved(product.skuId()));

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update("UPDATE orders SET payment_deadline_at = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(now.minusMinutes(1)), expiredOrder);
        String paidOrder = createPendingOrder(user2, store, product.skuId(), addr2, 1,
                "timeout-paid-" + user2.id().substring(0, 8));
        jdbcTemplate.update("UPDATE orders SET status = 'PAID', paid_at = ?, payment_deadline_at = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(now), java.sql.Timestamp.valueOf(now.minusMinutes(1)), paidOrder);
        jdbcTemplate.update("UPDATE orders SET payment_deadline_at = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(now.plusMinutes(5)), liveOrder);

        int cancelled = orderTimeoutService.scanExpiredOrders(now);
        assertEquals(1, cancelled);
        assertEquals("CANCELLED", orderStatus(expiredOrder));
        assertEquals("PAYMENT_TIMEOUT", jdbcTemplate.queryForObject(
                "SELECT cancel_reason FROM orders WHERE id = ?", String.class, expiredOrder));
        assertEquals("PENDING_PAYMENT", orderStatus(liveOrder));
        assertEquals("PAID", orderStatus(paidOrder));
        assertEquals(2L, reserved(product.skuId()));

        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND change_type = 'ORDER_RELEASE' AND biz_id = ?", store, expiredOrder));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.cancelled' AND aggregate_id = ?", store, expiredOrder));
        Map<String, Object> timeoutAudit = jdbcTemplate.queryForMap(
                "SELECT actor_type, action FROM audit_logs WHERE store_id = ? "
                        + "AND action = 'ORDER_CANCELLED' AND biz_id = ?", store, expiredOrder);
        assertEquals("SYSTEM", timeoutAudit.get("actor_type"));

        assertEquals(0, orderTimeoutService.scanExpiredOrders(now));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND change_type = 'ORDER_RELEASE' AND biz_id = ?", store, expiredOrder));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.cancelled' AND aggregate_id = ?", store, expiredOrder));

        // User cancel on an already timed-out order remains idempotent 200.
        ResponseEntity<JsonNode> lateCancel = TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + expiredOrder + "/cancel"), TestHttpSupport.map(),
                headersWithKey(user1, "late-cancel-" + user1.id().substring(0, 8)));
        assertEquals(200, lateCancel.getStatusCode().value());
        assertEquals("CANCELLED", lateCancel.getBody().path("data").path("status").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                + "AND change_type = 'ORDER_RELEASE' AND biz_id = ?", store, expiredOrder));
    }

    private String createPendingOrder(TestUser user, String store, String skuId, String addressId,
                                      int quantity, String idempotencyKey) {
        addCartItemDirect(user.id(), store, skuId, quantity);
        HttpHeaders headers = headersWithKey(user, idempotencyKey);
        ResponseEntity<JsonNode> response = TestHttpSupport.post(restTemplate, url("/api/mall/orders"),
                TestHttpSupport.map("store_id", store, "address_id", addressId), headers);
        assertEquals(201, response.getStatusCode().value(), String.valueOf(response.getBody()));
        return response.getBody().path("data").path("id").asText();
    }

    private HttpHeaders headersWithKey(TestUser user, String key) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null);
        headers.set("Idempotency-Key", key);
        return headers;
    }

    private long reserved(String skuId) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT reserved FROM inventory WHERE sku_id = ?", Long.class, skuId);
        return value == null ? 0L : value;
    }

    private String orderStatus(String orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private JsonNode parseJson(String json) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(json);
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }
}
