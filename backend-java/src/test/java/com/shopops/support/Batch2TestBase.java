package com.shopops.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import org.junit.jupiter.api.AfterEach;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared T15/T16/T17 integration helpers and cleanup. */
public abstract class Batch2TestBase extends OpsTestBase {
    @AfterEach
    void cleanBatch2Fixture() {
        for (String storeId : new ArrayList<>(createdStoreIds)) {
            List<String> paths = jdbcTemplate.queryForList(
                    "SELECT storage_path FROM ad_import_batches WHERE store_id = ? "
                            + "AND storage_path IS NOT NULL", String.class, storeId);
            for (String path : paths) {
                try {
                    Files.deleteIfExists(Paths.get(path));
                } catch (IOException ignored) {
                    // best effort temp cleanup
                }
            }
            jdbcTemplate.update("DELETE FROM ad_import_errors WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM ad_import_batches WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM ad_metrics_daily WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM ad_anomaly_findings WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM ad_campaigns WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM support_messages WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM support_tickets WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM notifications WHERE store_id = ?", storeId);
        }
    }

    protected ResponseEntity<JsonNode> uploadAdImport(String storeId, TestUser user, String key,
                                                      String fileName, String content,
                                                      String importMode) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        HttpHeaders headers = opsHeaders(user, storeId);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("file", new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return fileName;
            }
        });
        if (importMode != null) {
            form.add("import_mode", importMode);
        }
        return restTemplate.exchange(url("/api/ops/ads/imports"), HttpMethod.POST,
                new HttpEntity<>(form, headers), JsonNode.class);
    }

    protected String insertAdCampaignDirect(String storeId, String productId, String name,
                                            String status, long budgetCents) {
        String id = UuidV7.nextString();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO ad_campaigns (id, store_id, product_id, name, status, budget_cents, "
                        + "target_roas, start_at, end_at, approval_id, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, NULL, ?, NULL, NULL, 0, ?, ?)",
                id, storeId, productId, name, status, budgetCents,
                Timestamp.valueOf(now.minusDays(10)), Timestamp.valueOf(now), Timestamp.valueOf(now));
        return id;
    }

    protected void insertAdMetric(String storeId, String campaignId, LocalDateTime statDate,
                                  long impressions, long clicks, long spendCents,
                                  long conversions, long revenueCents) {
        jdbcTemplate.update(
                "INSERT INTO ad_metrics_daily (id, store_id, campaign_id, stat_date, impressions, "
                        + "clicks, spend_cents, conversions, revenue_cents, import_batch_id, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, NOW(3), NOW(3))",
                UuidV7.nextString(), storeId, campaignId,
                java.sql.Date.valueOf(statDate.toLocalDate()), impressions, clicks, spendCents,
                conversions, revenueCents);
    }

    protected String insertOrderRaw(String storeId, String userId, String status,
                                    LocalDateTime createdAt, LocalDateTime paidAt,
                                    LocalDateTime shippedAt, LocalDateTime deliveredAt,
                                    LocalDateTime completedAt, LocalDateTime cancelledAt,
                                    long totalItemCents, long discountCents, long freightCents,
                                    long payableCents, long refundedCents) {
        String id = UuidV7.nextString();
        Timestamp created = Timestamp.valueOf(createdAt == null
                ? LocalDateTime.now(ZoneOffset.UTC) : createdAt);
        Timestamp deadline = Timestamp.valueOf((createdAt == null
                ? LocalDateTime.now(ZoneOffset.UTC) : createdAt).plusHours(1));
        jdbcTemplate.update(
                "INSERT INTO orders (id, store_id, user_id, order_source, status, risk_level, "
                        + "total_item_cents, discount_cents, freight_cents, payable_cents, refunded_cents, "
                        + "coupon_discount_cents, shipping_address_json, payment_deadline_at, paid_at, "
                        + "shipped_at, delivered_at, completed_at, cancelled_at, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'NORMAL', ?, 'NONE', ?, ?, ?, ?, ?, 0, "
                        + "'{\"province\":\"测试\",\"city\":\"测试\",\"detail\":\"测试地址\"}', ?, ?, ?, ?, ?, ?, 0, ?, ?)",
                id, storeId, userId, status, totalItemCents, discountCents, freightCents,
                payableCents, refundedCents, deadline, ts(paidAt), ts(shippedAt), ts(deliveredAt),
                ts(completedAt), ts(cancelledAt), created, created);
        return id;
    }

    protected String insertOrderWithSingleItem(String storeId, String userId, String status,
                                               LocalDateTime createdAt, LocalDateTime paidAt,
                                               LocalDateTime shippedAt, LocalDateTime deliveredAt,
                                               LocalDateTime completedAt, long unitPrice)
            throws Exception {
        return null;
    }

    protected void insertOrderItemRaw(String storeId, String orderId, long unitPriceCents,
                                      int quantity, long lineAmountCents, long discountShareCents,
                                      long paidAmountCents) {
        jdbcTemplate.update(
                "INSERT INTO order_items (id, order_id, store_id, product_id, sku_id, title_snapshot, "
                        + "spec_snapshot_json, unit_price_cents, quantity, line_amount_cents, "
                        + "discount_share_cents, paid_amount_cents, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, '测试商品', NULL, ?, ?, ?, ?, ?, NOW(3), NOW(3))",
                UuidV7.nextString(), orderId, storeId, UuidV7.nextString(), UuidV7.nextString(),
                unitPriceCents, quantity, lineAmountCents, discountShareCents, paidAmountCents);
    }

    protected String insertPaymentRaw(String storeId, String orderId, String userId, String status,
                                      long amountCents, Integer attemptNo) {
        String id = UuidV7.nextString();
        jdbcTemplate.update(
                "INSERT INTO payments (id, order_id, store_id, user_id, amount_cents, attempt_no, "
                        + "status, channel, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, 'MOCK', NOW(3), NOW(3))",
                id, orderId, storeId, userId, amountCents, attemptNo == null ? 1 : attemptNo, status);
        return id;
    }

    protected String insertLogisticsRaw(String storeId, String orderId, String status,
                                        String trackingNo, LocalDateTime shippedAt,
                                        LocalDateTime createdAt) {
        String id = UuidV7.nextString();
        jdbcTemplate.update(
                "INSERT INTO logistics (id, store_id, order_id, shipment_type, tracking_no, carrier, "
                        + "status, shipped_at, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'ORIGINAL', ?, 'TEST', ?, ?, 0, ?, ?)",
                id, storeId, orderId, trackingNo, status, ts(shippedAt), ts(createdAt), ts(createdAt));
        return id;
    }

    protected String insertRefundSucceededRaw(String storeId, String orderId, String userId,
                                              long amountCents, LocalDateTime completedAt) {
        String id = UuidV7.nextString();
        Timestamp ts = Timestamp.valueOf(completedAt);
        jdbcTemplate.update(
                "INSERT INTO refunds (id, order_id, store_id, refund_type, status, reason_code, "
                        + "reason_text, amount_cents, item_refund_cents, freight_refund_cents, "
                        + "approval_id, requester_user_id, idempotency_key, version, completed_at, "
                        + "created_at, updated_at) VALUES (?, ?, ?, 'REFUND_ONLY', 'SUCCEEDED', 'OTHER', "
                        + "'测试退款', ?, ?, 0, ?, ?, ?, 0, ?, ?, ?)",
                id, orderId, storeId, amountCents, amountCents, UuidV7.nextString(), userId,
                "refund-" + id, ts, ts, ts);
        return id;
    }

    protected String createMallTicket(TestUser user, String storeId, String orderId,
                                      String intent, String content) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (orderId != null) {
            body.put("order_id", orderId);
        }
        if (intent != null) {
            body.put("intent", intent);
        }
        body.put("content", content);
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(),
                null, storeId);
        ResponseEntity<JsonNode> response = TestHttpSupport.post(restTemplate,
                url("/api/mall/support/tickets"), body, headers);
        if (response.getStatusCode().value() != 201) {
            throw new AssertionError("create ticket failed: " + response.getStatusCode() + " "
                    + response.getBody());
        }
        return response.getBody().path("data").path("id").asText();
    }

    protected ResponseEntity<JsonNode> postAuth(String path, TestUser user, Object body,
                                                String idempotencyKey) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(),
                null, null);
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        return TestHttpSupport.post(restTemplate, url(path), body, headers);
    }

    protected ResponseEntity<JsonNode> getAuth(String path, TestUser user) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(),
                null, null);
        return TestHttpSupport.get(restTemplate, url(path), headers);
    }

    protected void insertNotificationRaw(String storeId, String userId, String audience,
                                         String type, String title, String content,
                                         String status) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO notifications (id, store_id, user_id, audience, notification_type, "
                        + "title, content, payload_json, status, read_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, NULL, ?, NULL, ?, ?)",
                UuidV7.nextString(), storeId, userId, audience, type, title, content, status,
                Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    protected Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }
}
