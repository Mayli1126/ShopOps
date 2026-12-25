package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.support.OrderTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MallCartIT extends OrderTestBase {

    @Test
    void m02SingleStoreCartAmountRecalc() {
        TestUser user = newUser("cart_user");
        String store = newStore("Cart Store");
        String category = newCategory("Cart Category");
        ProductSku p1 = newOnlineProduct(store, category, "Cart Product One", 2000, 10);
        ProductSku p2 = newOnlineProduct(store, category, "Cart Product Two", 1500, 5);
        String otherStore = newStore("Other Cart Store");
        ProductSku otherProduct = newOnlineProduct(otherStore, category, "Other Product", 800, 3);

        ResponseEntity<JsonNode> added = TestHttpSupport.post(restTemplate, url("/api/mall/cart/items"),
                TestHttpSupport.map("store_id", store, "sku_id", p1.skuId(), "quantity", 2),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(201, added.getStatusCode().value(), String.valueOf(added.getBody()));
        JsonNode item = added.getBody().path("data");
        String itemId = item.path("id").asText();
        assertEquals(2, item.path("quantity").asInt());
        assertTrue(item.path("selected").asBoolean());
        assertTrue(item.path("valid").asBoolean());
        assertEquals(p1.productId(), item.path("product_id").asText());
        assertEquals("Cart Product One", item.path("title").asText());
        assertEquals(2000, item.path("unit_price_cents").asInt());
        assertEquals(4000, item.path("line_amount_cents").asInt());
        assertEquals(10, item.path("available").asInt());
        assertEquals("ONLINE", item.path("product_status").asText());
        assertTrue(item.path("spec_json").isObject());
        assertTrue(item.path("image_url").asText().startsWith("/seed/placeholders/"));
        assertFalse(added.getBody().toString().contains("cost_cents"));

        ResponseEntity<JsonNode> merged = TestHttpSupport.post(restTemplate, url("/api/mall/cart/items"),
                TestHttpSupport.map("store_id", store, "sku_id", p1.skuId(), "quantity", 1),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(201, merged.getStatusCode().value());
        assertEquals(3, merged.getBody().path("data").path("quantity").asInt());
        assertEquals(6000, merged.getBody().path("data").path("line_amount_cents").asInt());

        JsonNode cart = getCart(user, store);
        assertEquals(1, cart.path("items").size());
        assertEquals(6000, cart.path("total_item_cents").asInt());
        assertEquals(6000, cart.path("selected_amount_cents").asInt());
        assertEquals(3, cart.path("item_count").asInt());

        ResponseEntity<JsonNode> patched = patchItem(user, itemId,
                TestHttpSupport.map("quantity", 1));
        assertEquals(200, patched.getStatusCode().value(), String.valueOf(patched.getBody()));
        assertEquals(1, patched.getBody().path("data").path("quantity").asInt());
        assertEquals(2000, patched.getBody().path("data").path("line_amount_cents").asInt());
        cart = getCart(user, store);
        assertEquals(2000, cart.path("total_item_cents").asInt());
        assertEquals(2000, cart.path("selected_amount_cents").asInt());
        assertEquals(1, cart.path("item_count").asInt());

        ResponseEntity<JsonNode> unselected = patchItem(user, itemId,
                TestHttpSupport.map("selected", false));
        assertEquals(200, unselected.getStatusCode().value());
        assertFalse(unselected.getBody().path("data").path("selected").asBoolean());
        cart = getCart(user, store);
        assertEquals(2000, cart.path("total_item_cents").asInt());
        assertEquals(0, cart.path("selected_amount_cents").asInt());
        assertEquals(1, cart.path("item_count").asInt());

        ResponseEntity<JsonNode> reselected = patchItem(user, itemId,
                TestHttpSupport.map("quantity", 2, "selected", true));
        assertEquals(200, reselected.getStatusCode().value());
        assertTrue(reselected.getBody().path("data").path("selected").asBoolean());
        cart = getCart(user, store);
        assertEquals(4000, cart.path("selected_amount_cents").asInt());

        ResponseEntity<JsonNode> addedSecond = TestHttpSupport.post(restTemplate, url("/api/mall/cart/items"),
                TestHttpSupport.map("store_id", store, "sku_id", p2.skuId(), "quantity", 1),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(201, addedSecond.getStatusCode().value());
        cart = getCart(user, store);
        assertEquals(2, cart.path("items").size());
        assertEquals(5500, cart.path("total_item_cents").asInt());
        assertEquals(5500, cart.path("selected_amount_cents").asInt());
        assertEquals(3, cart.path("item_count").asInt());

        ResponseEntity<JsonNode> otherAdded = TestHttpSupport.post(restTemplate, url("/api/mall/cart/items"),
                TestHttpSupport.map("store_id", otherStore, "sku_id", otherProduct.skuId(), "quantity", 2),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(201, otherAdded.getStatusCode().value());
        JsonNode otherCart = getCart(user, otherStore);
        assertEquals(1, otherCart.path("items").size());
        assertEquals(1600, otherCart.path("total_item_cents").asInt());
        assertEquals(2, getCart(user, store).path("items").size());

        TestUser otherUser = newUser("cart_other");
        JsonNode emptyCart = getCart(otherUser, store);
        assertEquals(0, emptyCart.path("items").size());
        assertEquals(0, emptyCart.path("item_count").asInt());

        ResponseEntity<JsonNode> deleted = TestHttpSupport.delete(restTemplate,
                url("/api/mall/cart/items/" + itemId),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(200, deleted.getStatusCode().value());
        assertEquals("DELETED", deleted.getBody().path("data").path("status").asText());
        assertEquals(1, getCart(user, store).path("items").size());
        ResponseEntity<JsonNode> deletedAgain = TestHttpSupport.delete(restTemplate,
                url("/api/mall/cart/items/" + itemId),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(404, deletedAgain.getStatusCode().value());
        assertEquals("NOT_FOUND", deletedAgain.getBody().path("code").asText());

        ResponseEntity<JsonNode> anonymous = TestHttpSupport.get(restTemplate,
                url("/api/mall/cart?store_id=" + store),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null));
        assertEquals(401, anonymous.getStatusCode().value());
    }

    @Test
    void m02InvalidSkuExplicitPrompt() {
        TestUser user = newUser("cart_invalid");
        String store = newStore("Invalid Cart Store");
        String category = newCategory("Invalid Cart Category");
        ProductSku product = newOnlineProduct(store, category, "Invalid Target Product", 1000, 2);

        ResponseEntity<JsonNode> added = TestHttpSupport.post(restTemplate, url("/api/mall/cart/items"),
                TestHttpSupport.map("store_id", store, "sku_id", product.skuId(), "quantity", 1),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(201, added.getStatusCode().value());
        String itemId = added.getBody().path("data").path("id").asText();

        ResponseEntity<JsonNode> tooMany = patchItem(user, itemId, TestHttpSupport.map("quantity", 3));
        assertEquals(422, tooMany.getStatusCode().value());
        assertEquals("CART_ITEM_INVALID", tooMany.getBody().path("code").asText());

        jdbcTemplate.update("UPDATE inventory SET on_hand = 0 WHERE sku_id = ?", product.skuId());
        JsonNode cart = getCart(user, store);
        JsonNode invalid = cart.path("items").get(0);
        assertFalse(invalid.path("valid").asBoolean());
        assertEquals("INVENTORY_INSUFFICIENT", invalid.path("invalid_reason").asText());
        assertEquals(itemId, invalid.path("id").asText());
        String addressId = insertAddress(user.id(), "Receiver", "13800138000", "detail");
        ResponseEntity<JsonNode> preview = TestHttpSupport.post(restTemplate, url("/api/mall/checkout/preview"),
                TestHttpSupport.map("store_id", store, "address_id", addressId),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(409, preview.getStatusCode().value());
        assertEquals("INVENTORY_INSUFFICIENT", preview.getBody().path("code").asText());

        jdbcTemplate.update("UPDATE products SET status = 'OFFLINE' WHERE id = ?", product.productId());
        cart = getCart(user, store);
        assertEquals("PRODUCT_NOT_ONLINE", cart.path("items").get(0).path("invalid_reason").asText());
        assertEquals(1, cart.path("items").size(), "invalid cart item must remain");
        ResponseEntity<JsonNode> addOffline = TestHttpSupport.post(restTemplate, url("/api/mall/cart/items"),
                TestHttpSupport.map("store_id", store, "sku_id", product.skuId(), "quantity", 1),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(404, addOffline.getStatusCode().value());
        assertEquals("PRODUCT_NOT_ONLINE", addOffline.getBody().path("code").asText());
        ResponseEntity<JsonNode> patchOffline = patchItem(user, itemId, TestHttpSupport.map("quantity", 1));
        assertEquals(422, patchOffline.getStatusCode().value());
        assertEquals("CART_ITEM_INVALID", patchOffline.getBody().path("code").asText());
        ResponseEntity<JsonNode> previewOffline = TestHttpSupport.post(restTemplate, url("/api/mall/checkout/preview"),
                TestHttpSupport.map("store_id", store, "address_id", addressId),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(404, previewOffline.getStatusCode().value());
        assertEquals("PRODUCT_NOT_ONLINE", previewOffline.getBody().path("code").asText());
        HttpHeaders offlineHeaders = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null);
        offlineHeaders.set("Idempotency-Key", "offline-order-" + user.id().substring(0, 8));
        ResponseEntity<JsonNode> orderOffline = TestHttpSupport.post(restTemplate, url("/api/mall/orders"),
                TestHttpSupport.map("store_id", store, "address_id", addressId), offlineHeaders);
        assertEquals(404, orderOffline.getStatusCode().value());
        assertEquals("PRODUCT_NOT_ONLINE", orderOffline.getBody().path("code").asText());

        ProductSku disabled = newOnlineProduct(store, category, "Disabled Sku Product", 500, 5);
        jdbcTemplate.update("UPDATE product_skus SET status = 'DISABLED' WHERE id = ?", disabled.skuId());
        ResponseEntity<JsonNode> addDisabled = TestHttpSupport.post(restTemplate, url("/api/mall/cart/items"),
                TestHttpSupport.map("store_id", store, "sku_id", disabled.skuId(), "quantity", 1),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(422, addDisabled.getStatusCode().value());
        assertEquals("CART_ITEM_INVALID", addDisabled.getBody().path("code").asText());

        String otherStore = newStore("Cross Cart Store");
        ProductSku foreign = newOnlineProduct(otherStore, category, "Foreign Sku Product", 500, 5);
        ResponseEntity<JsonNode> mixed = TestHttpSupport.post(restTemplate, url("/api/mall/cart/items"),
                TestHttpSupport.map("store_id", store, "sku_id", foreign.skuId(), "quantity", 1),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(422, mixed.getStatusCode().value());
        assertEquals("MIXED_STORE_CART", mixed.getBody().path("code").asText());

        ProductSku lowStock = newOnlineProduct(store, category, "Low Stock Product", 500, 1);
        ResponseEntity<JsonNode> insufficient = TestHttpSupport.post(restTemplate, url("/api/mall/cart/items"),
                TestHttpSupport.map("store_id", store, "sku_id", lowStock.skuId(), "quantity", 2),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(409, insufficient.getStatusCode().value());
        assertEquals("INVENTORY_INSUFFICIENT", insufficient.getBody().path("code").asText());
    }

    @Test
    void m02MixedStoreCheckoutRejected() {
        TestUser user = newUser("cart_mixed");
        String storeA = newStore("Mixed Store A");
        String storeB = newStore("Mixed Store B");
        String category = newCategory("Mixed Category");
        ProductSku productA = newOnlineProduct(storeA, category, "Mixed A Product", 1000, 5);
        ProductSku productB = newOnlineProduct(storeB, category, "Mixed B Product", 1200, 5);
        String addressId = insertAddress(user.id(), "Mixed Receiver", "13900139000", "mixed detail");

        ResponseEntity<JsonNode> addA = TestHttpSupport.post(restTemplate, url("/api/mall/cart/items"),
                TestHttpSupport.map("store_id", storeA, "sku_id", productA.skuId(), "quantity", 1),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(201, addA.getStatusCode().value());
        String itemA = addA.getBody().path("data").path("id").asText();
        ResponseEntity<JsonNode> addB = TestHttpSupport.post(restTemplate, url("/api/mall/cart/items"),
                TestHttpSupport.map("store_id", storeB, "sku_id", productB.skuId(), "quantity", 1),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(201, addB.getStatusCode().value());
        String itemB = addB.getBody().path("data").path("id").asText();

        assertEquals(1, getCart(user, storeA).path("items").size());
        assertEquals(itemA, getCart(user, storeA).path("items").get(0).path("id").asText());
        assertEquals(1, getCart(user, storeB).path("items").size());

        ResponseEntity<JsonNode> mixedAdd = TestHttpSupport.post(restTemplate, url("/api/mall/cart/items"),
                TestHttpSupport.map("store_id", storeA, "sku_id", productB.skuId(), "quantity", 1),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(422, mixedAdd.getStatusCode().value());
        assertEquals("MIXED_STORE_CART", mixedAdd.getBody().path("code").asText());

        ResponseEntity<JsonNode> previewMixed = TestHttpSupport.post(restTemplate,
                url("/api/mall/checkout/preview"),
                TestHttpSupport.map("store_id", storeA, "address_id", addressId,
                        "cart_item_ids", java.util.List.of(itemB)),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(422, previewMixed.getStatusCode().value());
        assertEquals("MIXED_STORE_CART", previewMixed.getBody().path("code").asText());

        HttpHeaders orderHeaders = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null);
        orderHeaders.set("Idempotency-Key", "mixed-order-" + user.id().substring(0, 8));
        ResponseEntity<JsonNode> orderMixed = TestHttpSupport.post(restTemplate, url("/api/mall/orders"),
                TestHttpSupport.map("store_id", storeA, "address_id", addressId,
                        "cart_item_ids", java.util.List.of(itemB)), orderHeaders);
        assertEquals(422, orderMixed.getStatusCode().value());
        assertEquals("MIXED_STORE_CART", orderMixed.getBody().path("code").asText());
        assertEquals(0, countOrders());
        assertEquals(0, countReserved(productA.skuId()) + countReserved(productB.skuId()));

        ResponseEntity<JsonNode> previewOk = TestHttpSupport.post(restTemplate,
                url("/api/mall/checkout/preview"),
                TestHttpSupport.map("store_id", storeA, "address_id", addressId,
                        "cart_item_ids", java.util.List.of(itemA)),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(200, previewOk.getStatusCode().value(), String.valueOf(previewOk.getBody()));
        assertEquals(1000, previewOk.getBody().path("data").path("total_item_cents").asInt());
    }

    private JsonNode getCart(TestUser user, String storeId) {
        ResponseEntity<JsonNode> response = TestHttpSupport.get(restTemplate,
                url("/api/mall/cart?store_id=" + storeId),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        return response.getBody().path("data");
    }

    private ResponseEntity<JsonNode> patchItem(TestUser user, String itemId, Map<String, Object> body) {
        return TestHttpSupport.patch(restTemplate, url("/api/mall/cart/items/" + itemId), body,
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
    }

    private int countOrders() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class);
        return count == null ? 0 : count;
    }

    private long countReserved(String skuId) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT reserved FROM inventory WHERE sku_id = ?", Long.class, skuId);
        return value == null ? 0L : value;
    }
}
