package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.support.OrderTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MallOrderCreateIT extends OrderTestBase {

    @Test
    void m04ReserveOnOrderCreate() {
        TestUser user = newUser("order_user");
        String store = newStore("Order Create Store");
        String category = newCategory("Order Category");
        setOrderConfig(store, 5, 1000, 9900);
        ProductSku p1 = newOnlineProduct(store, category, "Order Product One", 3000, 10);
        ProductSku p2 = newOnlineProduct(store, category, "Order Product Two", 2000, 5);
        String addressId = insertAddress(user.id(), "收件人", "13800138000", "订单地址1号");
        addCartItemDirect(user.id(), store, p1.skuId(), 2);
        addCartItemDirect(user.id(), store, p2.skuId(), 1);

        ResponseEntity<JsonNode> preview = TestHttpSupport.post(restTemplate, url("/api/mall/checkout/preview"),
                TestHttpSupport.map("store_id", store, "address_id", addressId),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(200, preview.getStatusCode().value(), String.valueOf(preview.getBody()));
        JsonNode previewData = preview.getBody().path("data");
        assertEquals(8000, previewData.path("total_item_cents").asInt());
        assertEquals(0, previewData.path("discount_cents").asInt());
        assertEquals(1000, previewData.path("freight_cents").asInt());
        assertEquals(9000, previewData.path("payable_cents").asInt());
        assertEquals(2, previewData.path("items").size());
        JsonNode previewItem = previewData.path("items").get(0);
        assertEquals(addressId, previewData.path("address_id").asText());
        assertTrue(previewItem.has("cart_item_id"));
        assertTrue(previewItem.has("product_id"));
        assertTrue(previewItem.has("title"));
        assertTrue(previewItem.path("spec_json").isObject());
        assertTrue(previewItem.has("image_url"));
        assertTrue(previewItem.has("available"));
        assertTrue(previewItem.path("valid").asBoolean());
        assertFalse(previewItem.path("discount_share_cents").isMissingNode());
        assertFalse(preview.getBody().toString().contains("cost_cents"));
        assertEquals(0, count("SELECT COUNT(*) FROM orders"));
        assertEquals(0L, reserved(p1.skuId()));
        assertEquals(0L, reserved(p2.skuId()));
        assertEquals(2, count("SELECT COUNT(*) FROM cart_items WHERE cart_id IN "
                + "(SELECT id FROM carts WHERE user_id = ?)", user.id()));

        String key = "order-create-" + user.id().substring(0, 8);
        ResponseEntity<JsonNode> created = createOrder(user, key,
                TestHttpSupport.map("store_id", store, "address_id", addressId));
        assertEquals(201, created.getStatusCode().value(), String.valueOf(created.getBody()));
        JsonNode order = created.getBody().path("data");
        String orderId = order.path("id").asText();
        assertEquals(store, order.path("store_id").asText());
        assertEquals(user.id(), order.path("user_id").asText());
        assertEquals("NORMAL", order.path("order_source").asText());
        assertEquals("PENDING_PAYMENT", order.path("status").asText());
        assertEquals("NONE", order.path("risk_level").asText());
        assertEquals(8000, order.path("total_item_cents").asInt());
        assertEquals(0, order.path("discount_cents").asInt());
        assertEquals(1000, order.path("freight_cents").asInt());
        assertEquals(9000, order.path("payable_cents").asInt());
        assertEquals(0, order.path("refunded_cents").asInt());
        assertEquals(0, order.path("coupon_discount_cents").asInt());
        assertTrue(order.path("coupon_id").isMissingNode() || order.path("coupon_id").isNull());
        assertEquals("收件人", order.path("shipping_address_json").path("recipient").asText());
        assertEquals("13800138000", order.path("shipping_address_json").path("phone").asText());
        assertEquals("订单地址1号", order.path("shipping_address_json").path("detail").asText());
        assertEquals(2, order.path("items").size());
        assertEquals(0, order.path("payments").size());
        assertEquals(0, order.path("refunds").size());
        assertFalse(order.path("payment_deadline_at").asText().isBlank());
        assertEquals(0, order.path("version").asInt());
        JsonNode item = order.path("items").get(0);
        assertTrue(item.has("title_snapshot"));
        assertTrue(item.path("spec_snapshot_json").isObject());
        assertTrue(item.has("unit_price_cents"));
        assertTrue(item.has("line_amount_cents"));
        assertEquals(item.path("line_amount_cents").asLong(), item.path("paid_amount_cents").asLong());
        assertEquals(0, item.path("discount_share_cents").asInt());

        Long deadlineSeconds = jdbcTemplate.queryForObject(
                "SELECT TIMESTAMPDIFF(SECOND, created_at, payment_deadline_at) FROM orders WHERE id = ?",
                Long.class, orderId);
        assertEquals(300L, deadlineSeconds);
        assertEquals(1, count("SELECT COUNT(*) FROM orders WHERE store_id = ?", store));
        assertEquals(2, count("SELECT COUNT(*) FROM order_items WHERE order_id = ?", orderId));

        Map<String, Object> inv1 = jdbcTemplate.queryForMap(
                "SELECT on_hand, reserved, locked FROM inventory WHERE sku_id = ?", p1.skuId());
        assertEquals(2L, ((Number) inv1.get("reserved")).longValue());
        assertEquals(8L, ((Number) inv1.get("on_hand")).longValue() - ((Number) inv1.get("reserved")).longValue());
        assertEquals(1L, reserved(p2.skuId()));
        assertEquals(0L, count("SELECT COUNT(*) FROM cart_items WHERE cart_id IN "
                + "(SELECT id FROM carts WHERE user_id = ?)", user.id()));

        List<Map<String, Object>> logs = jdbcTemplate.queryForList(
                "SELECT change_type, delta_on_hand, delta_reserved, delta_locked, biz_type, biz_id, source "
                        + "FROM inventory_logs WHERE store_id = ? ORDER BY sku_id", store);
        assertEquals(2, logs.size());
        for (Map<String, Object> log : logs) {
            assertEquals("ORDER_RESERVE", log.get("change_type"));
            assertEquals(0L, ((Number) log.get("delta_on_hand")).longValue());
            assertEquals(0L, ((Number) log.get("delta_locked")).longValue());
            assertEquals("ORDER", log.get("biz_type"));
            assertEquals(orderId, log.get("biz_id"));
            assertEquals("MALL_ORDER", log.get("source"));
        }
        Map<String, Object> outbox = jdbcTemplate.queryForMap(
                "SELECT event_type, aggregate_type, aggregate_id, status, payload_json FROM outbox_events "
                        + "WHERE aggregate_id = ?", orderId);
        assertEquals("order.created", outbox.get("event_type"));
        assertEquals("ORDER", outbox.get("aggregate_type"));
        assertEquals("PENDING", outbox.get("status"));
        JsonNode payload = parseJson(String.valueOf(outbox.get("payload_json")));
        assertEquals(orderId, payload.path("order_id").asText());
        assertEquals(user.id(), payload.path("user_id").asText());
        assertEquals("NORMAL", payload.path("order_source").asText());
        assertEquals(9000, payload.path("payable_cents").asInt());
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE action = 'ORDER_CREATED' "
                + "AND biz_id = ?", orderId));

        ResponseEntity<JsonNode> detail = TestHttpSupport.get(restTemplate, url("/api/mall/orders/" + orderId),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(200, detail.getStatusCode().value());
        assertEquals(orderId, detail.getBody().path("data").path("id").asText());
        assertEquals(2, detail.getBody().path("data").path("items").size());
        assertTrue(detail.getBody().path("data").path("payments").isArray());
        assertEquals(0, detail.getBody().path("data").path("payments").size());
        assertTrue(detail.getBody().path("data").path("refunds").isArray());

        ResponseEntity<JsonNode> list = TestHttpSupport.get(restTemplate, url("/api/mall/orders?page=1&page_size=20"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(200, list.getStatusCode().value());
        assertEquals(1, list.getBody().path("data").path("total").asInt());
        JsonNode summary = list.getBody().path("data").path("items").get(0);
        assertEquals(orderId, summary.path("id").asText());
        assertFalse(summary.has("items"));
        assertFalse(summary.has("payments"));
        assertFalse(summary.has("refunds"));
        assertFalse(summary.has("shipping_address_json"));

        TestUser other = newUser("order_other");
        assertEquals(404, TestHttpSupport.get(restTemplate, url("/api/mall/orders/" + orderId),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), other.token(), null, null))
                .getStatusCode().value());
        assertEquals(0, TestHttpSupport.get(restTemplate, url("/api/mall/orders?status=PAID"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null))
                .getBody().path("data").path("total").asInt());
        assertEquals(400, TestHttpSupport.get(restTemplate, url("/api/mall/orders?status=UNKNOWN"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null))
                .getStatusCode().value());
        assertEquals(400, TestHttpSupport.get(restTemplate,
                url("/api/mall/orders?from=2026-01-02T00:00:00Z&to=2026-01-01T00:00:00Z"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null))
                .getStatusCode().value());
        assertEquals(401, TestHttpSupport.get(restTemplate, url("/api/mall/orders"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null)).getStatusCode().value());

        // Free-shipping threshold check (>= threshold -> freight 0) using a new cart item.
        setOrderConfig(store, 5, 1000, 5000);
        String cartItem = TestHttpSupport.post(restTemplate, url("/api/mall/cart/items"),
                TestHttpSupport.map("store_id", store, "sku_id", p2.skuId(), "quantity", 3),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null))
                .getBody().path("data").path("id").asText();
        ResponseEntity<JsonNode> freeShipping = TestHttpSupport.post(restTemplate,
                url("/api/mall/checkout/preview"),
                TestHttpSupport.map("store_id", store, "address_id", addressId,
                        "cart_item_ids", List.of(cartItem)),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(200, freeShipping.getStatusCode().value(), String.valueOf(freeShipping.getBody()));
        assertEquals(6000, freeShipping.getBody().path("data").path("total_item_cents").asInt());
        assertEquals(0, freeShipping.getBody().path("data").path("freight_cents").asInt());
        assertEquals(6000, freeShipping.getBody().path("data").path("payable_cents").asInt());

        // REAL store without store_configs falls back to bundled seed defaults (threshold 9900, flat 1000).
        String realStore = newStore("Fallback Real Store", "REAL");
        ProductSku realProduct = newOnlineProduct(realStore, category, "Fallback Product", 1000, 5);
        TestUser realUser = newUser("order_real");
        String realAddress = insertAddress(realUser.id(), "Real", "13700137000", "real detail");
        String realItem = TestHttpSupport.post(restTemplate, url("/api/mall/cart/items"),
                TestHttpSupport.map("store_id", realStore, "sku_id", realProduct.skuId(), "quantity", 1),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), realUser.token(), null, null))
                .getBody().path("data").path("id").asText();
        ResponseEntity<JsonNode> fallbackPreview = TestHttpSupport.post(restTemplate,
                url("/api/mall/checkout/preview"),
                TestHttpSupport.map("store_id", realStore, "address_id", realAddress,
                        "cart_item_ids", List.of(realItem)),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), realUser.token(), null, null));
        assertEquals(200, fallbackPreview.getStatusCode().value());
        assertEquals(1000, fallbackPreview.getBody().path("data").path("freight_cents").asInt());
        assertEquals(2000, fallbackPreview.getBody().path("data").path("payable_cents").asInt());
    }

    @Test
    void m04InsufficientNoNegativeOrPartial() {
        TestUser user = newUser("order_short");
        String store = newStore("Order Short Store");
        String category = newCategory("Short Category");
        setOrderConfig(store, 5, 1000, 9900);
        ProductSku p1 = newOnlineProduct(store, category, "Short Product One", 1000, 5);
        ProductSku p2 = newOnlineProduct(store, category, "Short Product Two", 2000, 5);
        String addressId = insertAddress(user.id(), "Short Receiver", "13800138001", "short detail");
        addCartItemDirect(user.id(), store, p1.skuId(), 2);
        addCartItemDirect(user.id(), store, p2.skuId(), 2);

        jdbcTemplate.update("UPDATE inventory SET on_hand = 1 WHERE sku_id = ?", p2.skuId());
        ResponseEntity<JsonNode> preview = TestHttpSupport.post(restTemplate, url("/api/mall/checkout/preview"),
                TestHttpSupport.map("store_id", store, "address_id", addressId),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(409, preview.getStatusCode().value());
        assertEquals("INVENTORY_INSUFFICIENT", preview.getBody().path("code").asText());

        ResponseEntity<JsonNode> failed = createOrder(user, "short-order-" + user.id().substring(0, 8),
                TestHttpSupport.map("store_id", store, "address_id", addressId));
        assertEquals(409, failed.getStatusCode().value());
        assertEquals("INVENTORY_INSUFFICIENT", failed.getBody().path("code").asText());

        assertEquals(0, count("SELECT COUNT(*) FROM orders WHERE store_id = ?", store));
        assertEquals(0, count("SELECT COUNT(*) FROM order_items WHERE store_id = ?", store));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ?", store));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ?", store));
        assertEquals(0L, reserved(p1.skuId()));
        assertEquals(0L, reserved(p2.skuId()));
        Map<String, Object> inv2 = jdbcTemplate.queryForMap(
                "SELECT on_hand, reserved, locked FROM inventory WHERE sku_id = ?", p2.skuId());
        assertEquals(1L, ((Number) inv2.get("on_hand")).longValue());
        assertEquals(0L, ((Number) inv2.get("reserved")).longValue());
        assertEquals(0L, ((Number) inv2.get("locked")).longValue());
        Integer negative = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory WHERE on_hand < 0 OR reserved < 0 OR locked < 0 "
                        + "OR on_hand - reserved - locked < 0", Integer.class);
        assertEquals(0, negative);
        assertEquals(2, count("SELECT COUNT(*) FROM cart_items WHERE cart_id IN "
                + "(SELECT id FROM carts WHERE user_id = ?)", user.id()));
    }

    @Test
    void m04IdempotencyNoDuplicateOrder() {
        TestUser user = newUser("order_idem");
        String store = newStore("Order Idem Store");
        String category = newCategory("Idem Category");
        setOrderConfig(store, 5, 1000, 9900);
        ProductSku p1 = newOnlineProduct(store, category, "Idem Product", 2500, 10);
        String address1 = insertAddress(user.id(), "Idem Receiver", "13800138002", "idem address 1");
        String address2 = insertAddress(user.id(), "Idem Receiver2", "13800138003", "idem address 2");
        addCartItemDirect(user.id(), store, p1.skuId(), 1);

        String key = "idem-order-" + user.id().substring(0, 8);
        ResponseEntity<JsonNode> first = createOrder(user, key,
                TestHttpSupport.map("store_id", store, "address_id", address1));
        assertEquals(201, first.getStatusCode().value(), String.valueOf(first.getBody()));
        String orderId = first.getBody().path("data").path("id").asText();
        assertEquals(1, count("SELECT COUNT(*) FROM orders WHERE store_id = ?", store));
        assertEquals(1, count("SELECT COUNT(*) FROM order_items WHERE store_id = ?", store));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ?", store));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ?", store));
        assertEquals(1L, reserved(p1.skuId()));
        assertEquals(0, count("SELECT COUNT(*) FROM cart_items WHERE cart_id IN "
                + "(SELECT id FROM carts WHERE user_id = ?)", user.id()));

        ResponseEntity<JsonNode> replay = createOrder(user, key,
                TestHttpSupport.map("store_id", store, "address_id", address1));
        assertEquals(201, replay.getStatusCode().value(), String.valueOf(replay.getBody()));
        assertEquals(orderId, replay.getBody().path("data").path("id").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM orders WHERE store_id = ?", store));
        assertEquals(1, count("SELECT COUNT(*) FROM order_items WHERE store_id = ?", store));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ?", store));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ?", store));
        assertEquals(1L, reserved(p1.skuId()));

        ResponseEntity<JsonNode> conflict = createOrder(user, key,
                TestHttpSupport.map("store_id", store, "address_id", address2));
        assertEquals(409, conflict.getStatusCode().value());
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.getBody().path("code").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM orders WHERE store_id = ?", store));

        ResponseEntity<JsonNode> missingHeader = TestHttpSupport.post(restTemplate, url("/api/mall/orders"),
                TestHttpSupport.map("store_id", store, "address_id", address1),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(400, missingHeader.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", missingHeader.getBody().path("code").asText());
        ResponseEntity<JsonNode> shortHeader = createOrder(user, "short",
                TestHttpSupport.map("store_id", store, "address_id", address1));
        assertEquals(400, shortHeader.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", shortHeader.getBody().path("code").asText());

        // FAILED idempotency record is retryable with the same key + same hash.
        TestUser retryUser = newUser("order_retry");
        String retryStore = newStore("Order Retry Store");
        ProductSku retryProduct = newOnlineProduct(retryStore, category, "Retry Product", 1000, 1);
        String retryAddress = insertAddress(retryUser.id(), "Retry", "13800138004", "retry detail");
        addCartItemDirect(retryUser.id(), retryStore, retryProduct.skuId(), 1);
        jdbcTemplate.update("UPDATE inventory SET on_hand = 0 WHERE sku_id = ?", retryProduct.skuId());
        String retryKey = "retry-order-" + retryUser.id().substring(0, 8);
        ResponseEntity<JsonNode> failedFirst = createOrder(retryUser, retryKey,
                TestHttpSupport.map("store_id", retryStore, "address_id", retryAddress));
        assertEquals(409, failedFirst.getStatusCode().value());
        assertEquals("INVENTORY_INSUFFICIENT", failedFirst.getBody().path("code").asText());
        jdbcTemplate.update("UPDATE inventory SET on_hand = 1 WHERE sku_id = ?", retryProduct.skuId());
        ResponseEntity<JsonNode> retried = createOrder(retryUser, retryKey,
                TestHttpSupport.map("store_id", retryStore, "address_id", retryAddress));
        assertEquals(201, retried.getStatusCode().value(), String.valueOf(retried.getBody()));
        assertEquals(1, count("SELECT COUNT(*) FROM orders WHERE store_id = ?", retryStore));
        assertEquals(1L, reserved(retryProduct.skuId()));
    }

    private ResponseEntity<JsonNode> createOrder(TestUser user, String key, Map<String, Object> body) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null);
        headers.set("Idempotency-Key", key);
        return TestHttpSupport.post(restTemplate, url("/api/mall/orders"), body, headers);
    }

    private long reserved(String skuId) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT reserved FROM inventory WHERE sku_id = ?", Long.class, skuId);
        return value == null ? 0L : value;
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
