package com.shopops.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import org.junit.jupiter.api.AfterEach;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared T13/T14 integration helpers for product ops and inventory/procurement tests. */
public abstract class OpsTestBase extends ApprovalTestBase {
    protected final List<String> createdCategoryIds = new ArrayList<>();

    @AfterEach
    void cleanOpsFixture() {
        for (String storeId : new ArrayList<>(createdStoreIds)) {
            jdbcTemplate.update("DELETE FROM purchase_order_receipts WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM purchase_orders WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM inventory_alerts WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM inventory_policies WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM inventory_logs WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM inventory WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM product_compliance_checks WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM product_versions WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM product_skus WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM products WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM refund_items WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM refunds WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM order_items WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM orders WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM anomaly_actions WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM anomaly_tickets WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM approval_events WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM approval_requests WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM outbox_events WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store_configs WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store_members WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM stores WHERE id = ?", storeId);
        }
        for (String categoryId : createdCategoryIds) {
            jdbcTemplate.update("DELETE FROM categories WHERE id = ?", categoryId);
        }
        createdCategoryIds.clear();
        createdStoreIds.clear();
        for (String userId : new ArrayList<>(createdUserIds)) {
            jdbcTemplate.update("DELETE FROM auth_sessions WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
        createdUserIds.clear();
        jdbcTemplate.update("DELETE FROM audit_logs");
        jdbcTemplate.update("DELETE FROM idempotency_records");
        jdbcTemplate.update("DELETE FROM processed_events");
    }

    protected String newCategory(String name) {
        String id = UuidV7.nextString();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO categories (id, name, parent_id, sort_no, status, created_at, updated_at) "
                        + "VALUES (?, ?, NULL, 0, 'ACTIVE', ?, ?)",
                id, name + "_" + id.substring(0, 8), Timestamp.valueOf(now), Timestamp.valueOf(now));
        createdCategoryIds.add(id);
        return id;
    }

    protected ResponseEntity<JsonNode> opsPost(String storeId, TestUser user, String path, Object body) {
        return TestHttpSupport.post(restTemplate, url(path), body, opsHeaders(user, storeId));
    }

    protected ResponseEntity<JsonNode> opsPut(String storeId, TestUser user, String path, Object body) {
        HttpHeaders headers = opsHeaders(user, storeId);
        return restTemplate.exchange(url(path), HttpMethod.PUT,
                new org.springframework.http.HttpEntity<>(body, headers), JsonNode.class);
    }

    protected ResponseEntity<JsonNode> opsGet(String storeId, TestUser user, String path) {
        return TestHttpSupport.get(restTemplate, url(path), opsHeaders(user, storeId));
    }

    protected ResponseEntity<JsonNode> opsPostKey(String storeId, TestUser user, String path,
                                                  Object body, String key) {
        HttpHeaders headers = opsHeaders(user, storeId);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return TestHttpSupport.post(restTemplate, url(path), body, headers);
    }

    protected Map<String, Object> productBody(String categoryId, String spuCode, String title,
                                              long priceCents, long costCents) {
        Map<String, Object> sku = new LinkedHashMap<>();
        sku.put("sku_code", spuCode + "-S1");
        sku.put("spec", Map.of("color", "black"));
        sku.put("price_cents", priceCents);
        sku.put("cost_cents", costCents);
        sku.put("active", true);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("spu_code", spuCode);
        body.put("category_id", categoryId);
        body.put("title", title);
        body.put("brand", "自有品牌");
        body.put("description", "优质商品描述，适合日常使用。");
        body.put("selling_points", List.of("卖点一", "卖点二"));
        body.put("images", List.of("https://example.com/img/p1.jpg"));
        body.put("skus", List.of(sku));
        return body;
    }

    protected ProductFixture createProduct(String storeId, TestUser user, String categoryId,
                                           String spuCode, String title, long priceCents,
                                           long costCents) {
        ResponseEntity<JsonNode> response = opsPost(storeId, user, "/api/ops/products",
                productBody(categoryId, spuCode, title, priceCents, costCents));
        if (response.getStatusCode().value() != 201) {
            throw new AssertionError("create product failed: " + response.getStatusCode()
                    + " " + response.getBody());
        }
        JsonNode data = response.getBody().path("data");
        return new ProductFixture(data.path("id").asText(), storeId,
                data.path("skus").get(0).path("id").asText(),
                data.path("skus").get(0).path("sku_code").asText());
    }

    protected void setInventoryDirect(String storeId, String skuId, long onHand, long reserved,
                                      long locked) {
        Map<String, Object> current = jdbcTemplate.queryForMap(
                "SELECT on_hand, reserved, locked FROM inventory WHERE store_id = ? AND sku_id = ?",
                storeId, skuId);
        long oldOnHand = ((Number) current.get("on_hand")).longValue();
        long oldReserved = ((Number) current.get("reserved")).longValue();
        long oldLocked = ((Number) current.get("locked")).longValue();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "UPDATE inventory SET on_hand = ?, reserved = ?, locked = ?, version = version + 1, "
                        + "updated_at = ? WHERE store_id = ? AND sku_id = ?",
                onHand, reserved, locked, Timestamp.valueOf(now), storeId, skuId);
        jdbcTemplate.update(
                "INSERT INTO inventory_logs (id, store_id, sku_id, change_type, delta_on_hand, "
                        + "delta_reserved, delta_locked, before_json, after_json, biz_type, biz_id, "
                        + "operator_id, source, trace_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'ADJUSTMENT', ?, ?, ?, ?, ?, 'TEST_SETUP', ?, NULL, 'TEST', "
                        + "NULL, ?, ?)",
                UuidV7.nextString(), storeId, skuId, onHand - oldOnHand, reserved - oldReserved,
                locked - oldLocked,
                "{\"on_hand\":" + oldOnHand + ",\"reserved\":" + oldReserved + ",\"locked\":" + oldLocked + "}",
                "{\"on_hand\":" + onHand + ",\"reserved\":" + reserved + ",\"locked\":" + locked + "}",
                UuidV7.nextString(), Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    protected long inventoryVersion(String storeId, String skuId) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT version FROM inventory WHERE store_id = ? AND sku_id = ?",
                Long.class, storeId, skuId);
        return value == null ? 0L : value;
    }

    protected Map<String, Object> inventoryRow(String storeId, String skuId) {
        return jdbcTemplate.queryForMap(
                "SELECT id, on_hand, reserved, locked, version FROM inventory "
                        + "WHERE store_id = ? AND sku_id = ?", storeId, skuId);
    }

    protected OrderItemFixture insertPaidOrderItem(String storeId, String buyerUserId, String productId,
                                                   String skuId, int quantity, long unitPriceCents,
                                                   LocalDateTime paidAt) {
        String orderId = UuidV7.nextString();
        String itemId = UuidV7.nextString();
        long lineAmount = unitPriceCents * quantity;
        Timestamp paidTs = Timestamp.valueOf(paidAt);
        Timestamp deadlineTs = Timestamp.valueOf(paidAt.plusHours(1));
        jdbcTemplate.update(
                "INSERT INTO orders (id, store_id, user_id, order_source, status, risk_level, "
                        + "total_item_cents, discount_cents, freight_cents, payable_cents, refunded_cents, "
                        + "coupon_discount_cents, shipping_address_json, payment_deadline_at, paid_at, "
                        + "version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'NORMAL', 'PAID', 'NONE', ?, 0, 0, ?, 0, 0, "
                        + "'{\"province\":\"测试\",\"city\":\"测试\",\"detail\":\"测试地址\"}', ?, ?, 0, ?, ?)",
                orderId, storeId, buyerUserId, lineAmount, lineAmount, deadlineTs, paidTs, paidTs,
                paidTs);
        jdbcTemplate.update(
                "INSERT INTO order_items (id, order_id, store_id, product_id, sku_id, title_snapshot, "
                        + "spec_snapshot_json, unit_price_cents, quantity, line_amount_cents, "
                        + "discount_share_cents, paid_amount_cents, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, '测试商品', NULL, ?, ?, ?, 0, ?, ?, ?)",
                itemId, orderId, storeId, productId, skuId, unitPriceCents, quantity, lineAmount,
                lineAmount, paidTs, paidTs);
        return new OrderItemFixture(orderId, itemId);
    }

    protected void insertSucceededRefund(String storeId, String orderId, String itemId,
                                         String buyerUserId, int quantity, long amountCents,
                                         LocalDateTime completedAt) {
        String refundId = UuidV7.nextString();
        Timestamp ts = Timestamp.valueOf(completedAt);
        jdbcTemplate.update(
                "INSERT INTO refunds (id, order_id, store_id, refund_type, status, reason_code, "
                        + "reason_text, amount_cents, item_refund_cents, freight_refund_cents, "
                        + "approval_id, requester_user_id, idempotency_key, version, completed_at, "
                        + "created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'REFUND_ONLY', 'SUCCEEDED', 'OTHER', '测试退款', ?, ?, 0, "
                        + "?, ?, ?, 0, ?, ?, ?)",
                refundId, orderId, storeId, amountCents, amountCents, UuidV7.nextString(),
                buyerUserId, "test-refund-" + refundId, ts, ts, ts);
        jdbcTemplate.update(
                "INSERT INTO refund_items (id, store_id, refund_id, order_item_id, quantity, "
                        + "amount_cents, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                UuidV7.nextString(), storeId, refundId, itemId, quantity, amountCents, ts, ts);
    }

    protected int countRows(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    protected ProductFixture toFixture(JsonNode product) {
        return new ProductFixture(product.path("id").asText(), product.path("store_id").asText(),
                product.path("skus").get(0).path("id").asText(),
                product.path("skus").get(0).path("sku_code").asText());
    }

    protected record ProductFixture(String productId, String storeId, String skuId, String skuCode) {
    }

    protected record OrderItemFixture(String orderId, String itemId) {
    }
}
