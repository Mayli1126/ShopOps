package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.aftersales.service.RefundCallbackServiceImpl;
import com.shopops.common.id.UuidV7;
import com.shopops.support.Batch2TestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestPropertySource(properties = "shopops.test.mock-action-handlers=false")
class CouponIT extends Batch2TestBase {

    @Autowired
    private RefundCallbackServiceImpl refundCallbackService;

    @Autowired
    private com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @AfterEach
    void cleanPromotionFixture() {
        for (String storeId : new ArrayList<>(createdStoreIds)) {
            jdbcTemplate.update("DELETE FROM coupon_usages WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM user_coupons WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM coupons WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM payments WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM refund_items WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM refunds WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM logistics WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store_configs WHERE store_id = ?", storeId);
        }
    }

    @Test
    void publishClaimLimitCheckoutRedeemAndFullRefundReturn() throws Exception {
        TestUser admin = newDirectUser("cp_admin", "管理员");
        String store = newStore(admin, "Coupon Store");
        TestUser ops = newMember(store, "cp_ops", "OPS", "运营");
        TestUser approver = newMember(store, "cp_appr", "APPROVER", "审批");
        TestUser cs = newMember(store, "cp_cs", "CS", "客服");
        String category = newCategory("coupon-flow");
        SkuFixture sku = createOnlineSku(store, category, "优惠券商品", 1000, 20);
        setOrderConfigDirect(store, 30, 0, 0);

        // invalid coupon create rejected
        Map<String, Object> bad = couponBody("坏券", "PERCENT_OFF", 0, 0, 10001, "ALL_STORE_PRODUCTS",
                null, 2, 1);
        assertEquals(400, opsPost(store, ops, "/api/ops/coupons", bad).getStatusCode().value());

        Map<String, Object> body = couponBody("满1000减500", "AMOUNT_OFF", 1000, 500, 0,
                "ALL_STORE_PRODUCTS", null, 2, 1);
        ResponseEntity<JsonNode> created = opsPost(store, ops, "/api/ops/coupons", body);
        assertEquals(201, created.getStatusCode().value(), String.valueOf(created.getBody()));
        JsonNode coupon = created.getBody().path("data");
        String couponId = coupon.path("id").asText();
        assertEquals("DRAFT", coupon.path("status").asText());
        assertEquals(0, coupon.path("claimed_quantity").asInt());
        assertEquals(403, opsPost(store, cs, "/api/ops/coupons", body).getStatusCode().value());

        ResponseEntity<JsonNode> proposal = propose(store, ops, "cp-pub-" + UuidV7.nextString(),
                "PUBLISH_COUPON", "APPROVAL", Map.of("coupon_id", couponId), "发布优惠券", null);
        assertEquals(202, proposal.getStatusCode().value(), String.valueOf(proposal.getBody()));
        String approvalId = proposal.getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> approved = approve(store, approver, approvalId,
                "cp-appr-" + UuidV7.nextString(), "同意");
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("EXECUTED", approved.getBody().path("data").path("status").asText());
        assertEquals("ACTIVE", couponStatus(couponId));
        assertEquals(409, opsPut(store, ops, "/api/ops/coupons/" + couponId,
                Map.of("name", "发布后改名")).getStatusCode().value());

        // Increase quantity requires APPROVAL and only increases total_quantity.
        ResponseEntity<JsonNode> inc = propose(store, ops, "cp-inc-" + UuidV7.nextString(),
                "INCREASE_COUPON_QUANTITY", "APPROVAL",
                Map.of("coupon_id", couponId, "delta", 1), "增发", null);
        assertEquals(202, inc.getStatusCode().value(), String.valueOf(inc.getBody()));
        String incApproval = inc.getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> incApproved = approve(store, approver, incApproval,
                "cp-inc-appr-" + UuidV7.nextString(), "同意增发");
        assertEquals(200, incApproved.getStatusCode().value(), String.valueOf(incApproved.getBody()));
        assertEquals("EXECUTED", incApproved.getBody().path("data").path("status").asText());
        Map<String, Object> couponRow = jdbcTemplate.queryForMap(
                "SELECT total_quantity, claimed_quantity, name FROM coupons WHERE id = ?", couponId);
        assertEquals(3, ((Number) couponRow.get("total_quantity")).intValue());
        assertEquals(0, ((Number) couponRow.get("claimed_quantity")).intValue());
        assertEquals("满1000减500", couponRow.get("name"));

        TestUser buyer1 = newDirectUser("cp_b1", "买家一");
        TestUser buyer2 = newDirectUser("cp_b2", "买家二");
        TestUser buyer3 = newDirectUser("cp_b3", "买家三");
        TestUser buyer4 = newDirectUser("cp_b4", "买家四");
        String address1 = insertAddressDirect(buyer1.id());

        ResponseEntity<JsonNode> mallList = TestHttpSupport.get(restTemplate,
                url("/api/mall/coupons?store_id=" + store),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null));
        assertEquals(200, mallList.getStatusCode().value(), String.valueOf(mallList.getBody()));
        assertEquals(1, mallList.getBody().path("data").path("total").asInt());

        String claimKey = "cp-claim-key-" + UuidV7.nextString();
        ResponseEntity<JsonNode> claim1 = mallPost(buyer1, "/api/mall/coupons/" + couponId + "/claim",
                null, claimKey);
        assertEquals(200, claim1.getStatusCode().value(), String.valueOf(claim1.getBody()));
        String userCoupon1 = claim1.getBody().path("data").path("id").asText();
        assertEquals("UNUSED", claim1.getBody().path("data").path("status").asText());
        assertEquals(1, claim1.getBody().path("data").path("claim_no").asInt());
        ResponseEntity<JsonNode> claimReplay = mallPost(buyer1,
                "/api/mall/coupons/" + couponId + "/claim", null, claimKey);
        assertEquals(200, claimReplay.getStatusCode().value());
        assertEquals(userCoupon1, claimReplay.getBody().path("data").path("id").asText());
        assertEquals(1, countRows("SELECT claimed_quantity FROM coupons WHERE id = ?", couponId));
        ResponseEntity<JsonNode> limit = mallPost(buyer1, "/api/mall/coupons/" + couponId + "/claim",
                null, "cp-claim-limit-" + UuidV7.nextString());
        assertEquals(409, limit.getStatusCode().value(), String.valueOf(limit.getBody()));
        assertEquals("COUPON_LIMIT_EXCEEDED", limit.getBody().path("code").asText());

        assertEquals(200, mallPost(buyer2, "/api/mall/coupons/" + couponId + "/claim", null,
                "cp-claim-b2-" + UuidV7.nextString()).getStatusCode().value());
        assertEquals(200, mallPost(buyer3, "/api/mall/coupons/" + couponId + "/claim", null,
                "cp-claim-b3-" + UuidV7.nextString()).getStatusCode().value());
        ResponseEntity<JsonNode> soldOut = mallPost(buyer4, "/api/mall/coupons/" + couponId + "/claim",
                null, "cp-claim-b4-" + UuidV7.nextString());
        assertEquals(409, soldOut.getStatusCode().value());
        assertEquals("COUPON_UNAVAILABLE", soldOut.getBody().path("code").asText());
        ResponseEntity<JsonNode> mallListAfter = TestHttpSupport.get(restTemplate,
                url("/api/mall/coupons?store_id=" + store),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null));
        assertEquals(0, mallListAfter.getBody().path("data").path("total").asInt());
        ResponseEntity<JsonNode> mine = getAuth("/api/mall/my-coupons", buyer1);
        assertEquals(1, mine.getBody().path("data").path("total").asInt());
        assertEquals(userCoupon1, mine.getBody().path("data").path("items").get(0).path("id").asText());

        String cartItemId = addCartItemDirect(buyer1.id(), store, sku.skuId(), 1);
        ResponseEntity<JsonNode> preview = mallPost(buyer1, "/api/mall/checkout/preview",
                TestHttpSupport.map("store_id", store, "address_id", address1,
                        "cart_item_ids", List.of(cartItemId), "coupon_id", userCoupon1), null);
        assertEquals(200, preview.getStatusCode().value(), String.valueOf(preview.getBody()));
        JsonNode previewData = preview.getBody().path("data");
        assertEquals(1000, previewData.path("total_item_cents").asLong());
        assertEquals(500, previewData.path("discount_cents").asLong());
        assertEquals(0, previewData.path("freight_cents").asLong());
        assertEquals(500, previewData.path("payable_cents").asLong());
        assertEquals(couponId, previewData.path("coupon_id").asText());
        assertEquals(500, previewData.path("items").get(0).path("discount_share_cents").asLong());
        ResponseEntity<JsonNode> badPreview = mallPost(buyer1, "/api/mall/checkout/preview",
                TestHttpSupport.map("store_id", store, "address_id", address1,
                        "cart_item_ids", List.of(cartItemId), "coupon_id", UuidV7.nextString()), null);
        assertEquals(409, badPreview.getStatusCode().value());

        String orderKey = "cp-order-key-" + UuidV7.nextString();
        ResponseEntity<JsonNode> orderResp = mallPost(buyer1, "/api/mall/orders",
                TestHttpSupport.map("store_id", store, "address_id", address1,
                        "cart_item_ids", List.of(cartItemId), "coupon_id", userCoupon1), orderKey);
        assertEquals(201, orderResp.getStatusCode().value(), String.valueOf(orderResp.getBody()));
        JsonNode order = orderResp.getBody().path("data");
        String orderId = order.path("id").asText();
        assertEquals(couponId, order.path("coupon_id").asText());
        assertEquals(500, order.path("coupon_discount_cents").asLong());
        assertEquals(500, order.path("discount_cents").asLong());
        assertEquals(500, order.path("payable_cents").asLong());
        assertEquals(500, order.path("items").get(0).path("discount_share_cents").asLong());
        assertEquals(500, order.path("items").get(0).path("paid_amount_cents").asLong());
        Map<String, Object> ucLocked = jdbcTemplate.queryForMap(
                "SELECT status, locked_order_id FROM user_coupons WHERE id = ?", userCoupon1);
        assertEquals("LOCKED", ucLocked.get("status"));
        assertEquals(orderId, ucLocked.get("locked_order_id"));
        assertEquals("LOCKED", jdbcTemplate.queryForObject(
                "SELECT status FROM coupon_usages WHERE order_id = ?", String.class, orderId));
        // locked coupon rejected in preview
        String cartItem2 = addCartItemDirect(buyer1.id(), store, sku.skuId(), 1);
        ResponseEntity<JsonNode> lockedPreview = mallPost(buyer1, "/api/mall/checkout/preview",
                TestHttpSupport.map("store_id", store, "address_id", address1,
                        "cart_item_ids", List.of(cartItem2), "coupon_id", userCoupon1), null);
        assertEquals(409, lockedPreview.getStatusCode().value());

        // Pay order: LOCKED -> USED once; repeat callback idempotent.
        assertEquals(200, mallPost(buyer1, "/api/mall/orders/" + orderId + "/pay", Map.of(),
                "cp-pay-" + UuidV7.nextString()).getStatusCode().value());
        String cbKey = "cp-mock-" + UuidV7.nextString();
        ResponseEntity<JsonNode> paid = mallPost(buyer1,
                "/api/mall/orders/" + orderId + "/pay/mock-callback", Map.of("outcome", "SUCCESS"), cbKey);
        assertEquals(200, paid.getStatusCode().value(), String.valueOf(paid.getBody()));
        Map<String, Object> ucUsed = jdbcTemplate.queryForMap(
                "SELECT status, used_order_id FROM user_coupons WHERE id = ?", userCoupon1);
        assertEquals("USED", ucUsed.get("status"));
        assertEquals(orderId, ucUsed.get("used_order_id"));
        assertEquals("USED", jdbcTemplate.queryForObject(
                "SELECT status FROM coupon_usages WHERE order_id = ?", String.class, orderId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'coupon.used' AND aggregate_id = ?", store, userCoupon1));
        ResponseEntity<JsonNode> paidReplay = mallPost(buyer1,
                "/api/mall/orders/" + orderId + "/pay/mock-callback", Map.of("outcome", "SUCCESS"), cbKey);
        assertEquals(200, paidReplay.getStatusCode().value());
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'coupon.used' AND aggregate_id = ?", store, userCoupon1));

        // Full refund callback returns coupon (USED -> UNUSED, usage RETURNED).
        String refundId = UuidV7.nextString();
        String paymentRefundNo = "PREF-" + UuidV7.nextString();
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC));
        jdbcTemplate.update(
                "INSERT INTO refunds (id, order_id, store_id, refund_type, status, reason_code, "
                        + "reason_text, amount_cents, item_refund_cents, freight_refund_cents, "
                        + "approval_id, requester_user_id, idempotency_key, payment_refund_no, version, "
                        + "created_at, updated_at) VALUES (?, ?, ?, 'REFUND_ONLY', 'REFUNDING', 'OTHER', "
                        + "'全额退款', 500, 500, 0, ?, ?, ?, ?, 0, ?, ?)",
                refundId, orderId, store, UuidV7.nextString(), buyer1.id(),
                "cp-refund-idem-" + UuidV7.nextString(), paymentRefundNo, now, now);
        Map<String, Object> refundPayload = new LinkedHashMap<>();
        refundPayload.put("refund_id", refundId);
        refundPayload.put("order_id", orderId);
        refundPayload.put("amount_cents", 500);
        refundPayload.put("payment_refund_no", paymentRefundNo);
        refundPayload.put("external_refund_no", "EXT-" + UuidV7.nextString());
        refundPayload.put("completed_at", Instant.now().toString());
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("event_id", "cb-" + UuidV7.nextString());
        envelope.put("event_type", "refund.succeeded");
        envelope.put("occurred_at", Instant.now().toString());
        envelope.put("provider", "mock");
        envelope.put("payload", refundPayload);
        var ack = refundCallbackService.handle("mock", "cb-" + UuidV7.nextString(),
                objectMapper.readTree(objectMapper.writeValueAsString(envelope)),
                LocalDateTime.now(ZoneOffset.UTC));
        assertEquals("PROCESSED", ack.outcome());
        Map<String, Object> ucReturned = jdbcTemplate.queryForMap(
                "SELECT status, used_order_id, used_at FROM user_coupons WHERE id = ?", userCoupon1);
        assertEquals("UNUSED", ucReturned.get("status"));
        assertNull(ucReturned.get("used_order_id"));
        assertEquals("RETURNED", jdbcTemplate.queryForObject(
                "SELECT status FROM coupon_usages WHERE order_id = ?", String.class, orderId));
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, orderId));
        assertTrue(countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'coupon.released' AND aggregate_id = ?", store, userCoupon1) >= 1);
        // Coupon still usable after full refund before expiry; stats reflect counts.
        ResponseEntity<JsonNode> detail = opsGet(store, cs, "/api/ops/coupons/" + couponId);
        JsonNode stats = detail.getBody().path("data").path("stats");
        assertEquals(3, stats.path("claimed_quantity").asInt());
        assertEquals(0, stats.path("used_quantity").asInt());
        assertEquals(1, stats.path("returned_quantity").asInt());
        assertEquals(500, stats.path("used_amount_cents").asLong());

        // Permissions / cross-store isolation.
        assertEquals(403, opsPost(store, cs, "/api/ops/coupons/" + couponId + "/pause", null)
                .getStatusCode().value());
        TestUser otherAdmin = newDirectUser("cp_other", "其他管理员");
        String otherStore = newStore(otherAdmin, "Other Coupon Store");
        assertEquals(403, opsGet(otherStore, otherAdmin, "/api/ops/coupons/" + couponId)
                .getStatusCode().value());
        assertNotNull(userCoupon1);
    }

    @Test
    void cancelReleasesCouponLockAndRejectsReuseWhileLocked() {
        TestUser admin = newDirectUser("cpc_admin", "管理员");
        String store = newStore(admin, "Coupon Cancel Store");
        TestUser ops = newMember(store, "cpc_ops", "OPS", "运营");
        TestUser approver = newMember(store, "cpc_appr", "APPROVER", "审批");
        String category = newCategory("coupon-cancel");
        SkuFixture sku = createOnlineSku(store, category, "取消券商品", 1000, 20);
        setOrderConfigDirect(store, 30, 0, 0);
        String couponId = createPublishedCoupon(store, ops, approver, "取消测试券", 1000, 300, 1);
        TestUser buyer = newDirectUser("cpc_buyer", "买家");
        String addressId = insertAddressDirect(buyer.id());
        ResponseEntity<JsonNode> claim = mallPost(buyer, "/api/mall/coupons/" + couponId + "/claim",
                null, "cpc-claim-" + UuidV7.nextString());
        assertEquals(200, claim.getStatusCode().value(), String.valueOf(claim.getBody()));
        String userCouponId = claim.getBody().path("data").path("id").asText();
        String cartItemId = addCartItemDirect(buyer.id(), store, sku.skuId(), 1);
        ResponseEntity<JsonNode> orderResp = mallPost(buyer, "/api/mall/orders",
                TestHttpSupport.map("store_id", store, "address_id", addressId,
                        "cart_item_ids", List.of(cartItemId), "coupon_id", userCouponId),
                "cpc-order-" + UuidV7.nextString());
        assertEquals(201, orderResp.getStatusCode().value(), String.valueOf(orderResp.getBody()));
        String orderId = orderResp.getBody().path("data").path("id").asText();
        assertEquals("LOCKED", jdbcTemplate.queryForObject(
                "SELECT status FROM user_coupons WHERE id = ?", String.class, userCouponId));
        ResponseEntity<JsonNode> cancelled = mallPost(buyer, "/api/mall/orders/" + orderId + "/cancel",
                Map.of("reason", "取消订单"), "cpc-cancel-" + UuidV7.nextString());
        assertEquals(200, cancelled.getStatusCode().value(), String.valueOf(cancelled.getBody()));
        Map<String, Object> uc = jdbcTemplate.queryForMap(
                "SELECT status, locked_order_id FROM user_coupons WHERE id = ?", userCouponId);
        assertEquals("UNUSED", uc.get("status"));
        assertNull(uc.get("locked_order_id"));
        assertEquals("RELEASED", jdbcTemplate.queryForObject(
                "SELECT status FROM coupon_usages WHERE order_id = ?", String.class, orderId));
        assertTrue(countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'coupon.released' AND aggregate_id = ?", store, userCouponId) >= 1);
    }

    private String createPublishedCoupon(String store, TestUser ops, TestUser approver, String name,
                                         long threshold, long amount, int total) {
        ResponseEntity<JsonNode> created = opsPost(store, ops, "/api/ops/coupons",
                couponBody(name, "AMOUNT_OFF", threshold, amount, 0, "ALL_STORE_PRODUCTS", null,
                        total, 1));
        assertEquals(201, created.getStatusCode().value(), String.valueOf(created.getBody()));
        String couponId = created.getBody().path("data").path("id").asText();
        ResponseEntity<JsonNode> proposal = propose(store, ops, "cp-pub-" + UuidV7.nextString(),
                "PUBLISH_COUPON", "APPROVAL", Map.of("coupon_id", couponId), "发布优惠券", null);
        assertEquals(202, proposal.getStatusCode().value(), String.valueOf(proposal.getBody()));
        String approvalId = proposal.getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> approved = approve(store, approver, approvalId,
                "cp-appr-" + UuidV7.nextString(), "同意");
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("EXECUTED", approved.getBody().path("data").path("status").asText());
        return couponId;
    }

    private Map<String, Object> couponBody(String name, String type, long threshold, long amount,
                                           int rateBps, String scopeType, List<String> scopeIds,
                                           int total, int perUser) {
        Instant now = Instant.now();
        Map<String, Object> body = TestHttpSupport.map("name", name, "coupon_type", type,
                "threshold_cents", threshold, "discount_amount_cents", amount,
                "discount_rate_bps", rateBps, "scope_type", scopeType,
                "total_quantity", total, "per_user_limit", perUser,
                "claim_start_at", now.minusSeconds(3600).toString(),
                "claim_end_at", now.plusSeconds(3600).toString(),
                "use_start_at", now.minusSeconds(3600).toString(),
                "use_end_at", now.plusSeconds(3600).toString());
        if (scopeIds != null) {
            body.put("scope_ids_json", scopeIds);
        }
        return body;
    }

    private SkuFixture createOnlineSku(String storeId, String categoryId, String title,
                                       long priceCents, long onHand) {
        String productId = UuidV7.nextString();
        String skuId = UuidV7.nextString();
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC));
        jdbcTemplate.update("INSERT INTO products (id, store_id, spu_code, category_id, title, "
                        + "brand, description, selling_points_json, images_json, status, "
                        + "current_version_no, compliance_status, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, 'Test', 'desc', '[\"p\"]', '[\"https://e.com/p.jpg\"]', "
                        + "'ONLINE', 1, 'PASS', 0, ?, ?)",
                productId, storeId, "SPU-" + productId, categoryId, title, now, now);
        jdbcTemplate.update("INSERT INTO product_skus (id, store_id, product_id, sku_code, spec_json, "
                        + "price_cents, cost_cents, status, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, '{\"color\":\"default\"}', ?, ?, 'ACTIVE', 0, ?, ?)",
                skuId, storeId, productId, "SKU-" + skuId, priceCents, Math.max(1, priceCents / 2),
                now, now);
        jdbcTemplate.update("INSERT INTO inventory (id, store_id, sku_id, on_hand, reserved, locked, "
                        + "version, created_at, updated_at) VALUES (?, ?, ?, ?, 0, 0, 0, ?, ?)",
                UuidV7.nextString(), storeId, skuId, onHand, now, now);
        return new SkuFixture(productId, skuId);
    }

    private void setOrderConfigDirect(String storeId, int timeout, int freight, int threshold) {
        String json = "{\"payment_timeout_minutes\":" + timeout + ",\"freight_flat_cents\":"
                + freight + ",\"free_shipping_threshold_cents\":" + threshold
                + ",\"payment_callback_window_minutes\":5,\"payment_pending_stuck_hours\":24}";
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC));
        jdbcTemplate.update("INSERT INTO store_configs (id, store_id, config_type, config_json, "
                        + "version, updated_by, created_at, updated_at) VALUES (?, ?, 'ORDER', ?, 0, "
                        + "NULL, ?, ?) ON DUPLICATE KEY UPDATE config_json = VALUES(config_json), "
                        + "updated_at = VALUES(updated_at)",
                UuidV7.nextString(), storeId, json, now, now);
    }

    private String insertAddressDirect(String userId) {
        String id = UuidV7.nextString();
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC));
        jdbcTemplate.update("INSERT INTO user_addresses (id, user_id, recipient, phone, province, "
                        + "city, district, detail, is_default, created_at, updated_at) "
                        + "VALUES (?, ?, '收件人', '13800138000', '省', '市', '区', '地址', TRUE, ?, ?)",
                id, userId, now, now);
        return id;
    }

    private String addCartItemDirect(String userId, String storeId, String skuId, int quantity) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC));
        String cartId = jdbcTemplate.query(
                        "SELECT id FROM carts WHERE user_id = ? AND store_id = ?",
                        (rs, rowNum) -> rs.getString("id"), userId, storeId)
                .stream().findFirst().orElse(null);
        if (cartId == null) {
            cartId = UuidV7.nextString();
            jdbcTemplate.update("INSERT INTO carts (id, store_id, user_id, created_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?)", cartId, storeId, userId, now, now);
        }
        String itemId = UuidV7.nextString();
        jdbcTemplate.update("INSERT INTO cart_items (id, cart_id, store_id, sku_id, quantity, "
                        + "selected, created_at, updated_at) VALUES (?, ?, ?, ?, ?, TRUE, ?, ?)",
                itemId, cartId, storeId, skuId, quantity, now, now);
        return itemId;
    }

    private ResponseEntity<JsonNode> mallPost(TestUser user, String path, Object body, String key) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return TestHttpSupport.post(restTemplate, url(path), body, headers);
    }

    private String couponStatus(String couponId) {
        return jdbcTemplate.queryForObject("SELECT status FROM coupons WHERE id = ?",
                String.class, couponId);
    }

    private record SkuFixture(String productId, String skuId) {
    }
}
