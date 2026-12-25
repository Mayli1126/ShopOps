package com.shopops.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.id.UuidV7;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared T12 refund/return/inspection/compensation HTTP helpers. */
public abstract class RefundTestBase extends LogisticsTestBase {
    protected ResponseEntity<JsonNode> requestRefund(TestUser user, String orderId, String key,
                                                     String refundType, String reasonCode,
                                                     String reasonText, String... itemIds) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("refund_type", refundType);
        List<Map<String, Object>> items = new ArrayList<>();
        for (String itemId : itemIds) {
            items.add(TestHttpSupport.map("order_item_id", itemId));
        }
        body.put("items", items);
        body.put("reason_code", reasonCode);
        if (reasonText != null) {
            body.put("reason_text", reasonText);
        }
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null,
                null);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + orderId + "/refund-requests"), body, headers);
    }

    protected ResponseEntity<JsonNode> refundRequestRaw(TestUser user, String orderId, String key,
                                                        Object body) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null,
                null);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + orderId + "/refund-requests"), body, headers);
    }

    protected ResponseEntity<JsonNode> getOwnerRefund(TestUser user, String refundId) {
        return ownerGet(user, "/api/mall/refunds/" + refundId);
    }

    protected ResponseEntity<JsonNode> cancelRefund(TestUser user, String refundId, String key) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null,
                null);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return TestHttpSupport.post(restTemplate,
                url("/api/mall/refunds/" + refundId + "/cancel"), null, headers);
    }

    protected ResponseEntity<JsonNode> submitReturnShipment(TestUser user, String refundId,
                                                            String key, String trackingNo) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null,
                null);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return TestHttpSupport.post(restTemplate,
                url("/api/mall/refunds/" + refundId + "/return-shipment"),
                trackingNo == null ? Map.of() : TestHttpSupport.map("tracking_no", trackingNo),
                headers);
    }

    protected ResponseEntity<JsonNode> opsPost(TestUser user, String storeId, String path,
                                               String key, Object body) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null,
                storeId);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return TestHttpSupport.post(restTemplate, url(path), body, headers);
    }

    protected ResponseEntity<JsonNode> opsReturnReceived(TestUser ops, String storeId,
                                                         String refundId, String key) {
        return opsPost(ops, storeId, "/api/ops/refunds/" + refundId + "/return-received", key, null);
    }

    protected ResponseEntity<JsonNode> opsInspection(TestUser ops, String storeId, String refundId,
                                                     String key, String result, String notes,
                                                     Map<String, Object> evidence) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (result != null) {
            body.put("result", result);
        }
        if (notes != null) {
            body.put("notes", notes);
        }
        if (evidence != null) {
            body.put("evidence", evidence);
        }
        return opsPost(ops, storeId, "/api/ops/refunds/" + refundId + "/inspection", key, body);
    }

    protected ResponseEntity<JsonNode> opsManualClose(TestUser ops, String storeId, String refundId,
                                                      String key, String reason) {
        return opsPost(ops, storeId, "/api/ops/refunds/" + refundId + "/manual-close", key,
                reason == null ? Map.of() : TestHttpSupport.map("reason", reason));
    }

    protected ResponseEntity<JsonNode> listOpsRefunds(TestUser ops, String storeId, String query) {
        return opsGet(ops, storeId, "/api/ops/refunds" + (query == null ? "" : query));
    }

    protected ResponseEntity<JsonNode> getOpsRefund(TestUser ops, String storeId, String refundId) {
        return opsGet(ops, storeId, "/api/ops/refunds/" + refundId);
    }

    protected ResponseEntity<JsonNode> proposeAction(TestUser ops, String storeId, String key,
                                                     String actionType, Map<String, Object> params,
                                                     String summary) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action_type", actionType);
        body.put("approval_mode", "APPROVAL");
        body.put("params", params);
        if (summary != null) {
            body.put("summary", summary);
        }
        return opsPost(ops, storeId, "/api/ops/actions", key, body);
    }

    protected ResponseEntity<JsonNode> proposeRefund(TestUser ops, String storeId, String key,
                                                     String orderId, String refundType,
                                                     String reasonCode, String... itemIds) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (String itemId : itemIds) {
            items.add(TestHttpSupport.map("order_item_id", itemId));
        }
        return proposeAction(ops, storeId, key, "CREATE_REFUND",
                TestHttpSupport.map("order_id", orderId, "refund_type", refundType,
                        "items", items, "reason_code", reasonCode), "退款申请");
    }

    protected ResponseEntity<JsonNode> proposeCompensation(TestUser ops, String storeId,
                                                           String key, String orderId,
                                                           long amountCents, String reasonCode) {
        return proposeAction(ops, storeId, key, "CREATE_COMPENSATION",
                TestHttpSupport.map("order_id", orderId, "amount_cents", amountCents,
                        "reason_code", reasonCode), "服务补偿");
    }

    protected ResponseEntity<JsonNode> approve(TestUser approver, String storeId, String approvalId,
                                               String key) {
        return opsPost(approver, storeId, "/api/ops/approvals/" + approvalId + "/approve", key,
                Map.of("comment", "同意"));
    }

    protected ResponseEntity<JsonNode> reject(TestUser approver, String storeId, String approvalId,
                                              String key, String reason) {
        return opsPost(approver, storeId, "/api/ops/approvals/" + approvalId + "/reject", key,
                TestHttpSupport.map("reason", reason));
    }

    protected ResponseEntity<JsonNode> requestRevision(TestUser approver, String storeId,
                                                       String approvalId, String key,
                                                       String reason) {
        return opsPost(approver, storeId, "/api/ops/approvals/" + approvalId + "/request-revision",
                key, TestHttpSupport.map("reason", reason));
    }

    protected ResponseEntity<JsonNode> cancelApproval(TestUser requester, String storeId,
                                                      String approvalId, String key,
                                                      String reason) {
        return opsPost(requester, storeId, "/api/ops/approvals/" + approvalId + "/cancel", key,
                TestHttpSupport.map("reason", reason));
    }

    protected String approvalId(ResponseEntity<JsonNode> response) {
        if (response.getStatusCode().value() != 202) {
            throw new AssertionError("Expected 202 from proposal, got "
                    + response.getStatusCode().value() + " " + response.getBody());
        }
        return response.getBody().path("data").path("approval_id").asText();
    }

    protected void setRefundConfig(String storeId, int returnWindowDays, long compensationMaxCents) {
        String json = "{\"return_window_days\":" + returnWindowDays
                + ",\"compensation_max_cents\":" + compensationMaxCents + "}";
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO store_configs (id, store_id, config_type, config_json, version, updated_by, "
                        + "created_at, updated_at) VALUES (?, ?, 'REFUND', ?, 0, NULL, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE config_json = VALUES(config_json), updated_at = VALUES(updated_at)",
                UuidV7.nextString(), storeId, json, Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    protected long inventoryOnHand(String storeId, String skuId) {
        Object value = jdbcTemplate.queryForMap(
                "SELECT on_hand FROM inventory WHERE store_id = ? AND sku_id = ?",
                storeId, skuId).get("on_hand");
        return ((Number) value).longValue();
    }

    protected int refundRestockLogs(String refundId) {
        return count("SELECT COUNT(*) FROM inventory_logs WHERE biz_type = 'REFUND' AND biz_id = ? "
                + "AND change_type = 'REFUND_RESTOCK'", refundId);
    }

    protected Map<String, Object> refundRow(String refundId) {
        return jdbcTemplate.queryForMap("SELECT * FROM refunds WHERE id = ?", refundId);
    }

    protected ResponseEntity<JsonNode> deliverPaidOrder(ShippedSetup shipped, Instant eventTime) {
        return deliverViaCallback(shipped, eventTime);
    }

    protected ResponseEntity<JsonNode> ownerOrder(TestUser user, String orderId) {
        return ownerGet(user, "/api/mall/orders/" + orderId);
    }

    protected Map<String, Object> refundCallbackEnvelope(String callbackId, String eventType,
                                                         String refundId, String orderId,
                                                         long amountCents, String paymentRefundNo,
                                                         String externalRefundNo, String failureReason,
                                                         Instant completedAt) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("event_id", callbackId);
        envelope.put("event_type", eventType);
        envelope.put("occurred_at", Instant.now().toString());
        envelope.put("provider", "mock");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("refund_id", refundId);
        payload.put("order_id", orderId);
        payload.put("amount_cents", amountCents);
        payload.put("payment_refund_no", paymentRefundNo);
        if (externalRefundNo != null) {
            payload.put("external_refund_no", externalRefundNo);
        }
        if (failureReason != null) {
            payload.put("failure_reason", failureReason);
        }
        if (completedAt != null) {
            payload.put("completed_at", completedAt.toString());
        }
        envelope.put("payload", payload);
        return envelope;
    }

    protected SignedCallback signRefundCallback(String callbackId, String eventType,
                                                String refundId, String orderId,
                                                long amountCents, String paymentRefundNo,
                                                String externalRefundNo, String failureReason,
                                                Instant completedAt, Instant timestamp) {
        Map<String, Object> envelope = refundCallbackEnvelope(callbackId, eventType, refundId,
                orderId, amountCents, paymentRefundNo, externalRefundNo, failureReason, completedAt);
        return signEnvelope(callbackId, timestamp.getEpochSecond(), envelope);
    }

    protected ResponseEntity<JsonNode> sendRefundCallbackBody(String callbackId,
                                                              Map<String, Object> envelope) {
        try {
            String raw = objectMapper.writeValueAsString(envelope);
            String timestamp = String.valueOf(Instant.now().getEpochSecond());
            String signature = hmacHex(TEST_MOCK_SECRET, timestamp + "." + callbackId + "." + raw);
            return sendCallback("mock", callbackId, timestamp, raw, signature);
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    protected void paySuccess(TestUser user, String orderId) {
        String suffix = UuidV7.nextString();
        ResponseEntity<JsonNode> pay = payOrder(user, orderId, "t12-pay-" + suffix);
        if (pay.getStatusCode().value() != 200) {
            throw new AssertionError("pay failed: " + pay.getStatusCode() + " " + pay.getBody());
        }
        ResponseEntity<JsonNode> cb = mockCallback(user, orderId, "t12-cb-" + suffix, "SUCCESS");
        if (cb.getStatusCode().value() != 200) {
            throw new AssertionError("mock callback failed: " + cb.getStatusCode() + " " + cb.getBody());
        }
    }

    protected TwoItemOrder createPaidTwoItemOrder(TestUser user, String prefix, long price1,
                                                  long price2, int quantity, long onHand) {
        String store = newStore(prefix + " Store");
        String category = newCategory(prefix + " Category");
        setPaymentOrderConfig(store, 30, 1000, 9900, 5, 24);
        ProductSku p1 = newOnlineProduct(store, category, prefix + " Product 1", price1, onHand);
        ProductSku p2 = newOnlineProduct(store, category, prefix + " Product 2", price2, onHand);
        String addressId = insertAddress(user.id(), "收件人", "13800138000", "退款测试地址");
        addCartItemDirect(user.id(), store, p1.skuId(), quantity);
        addCartItemDirect(user.id(), store, p2.skuId(), quantity);
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null,
                null);
        headers.set("Idempotency-Key", "t12-two-order-" + UuidV7.nextString());
        ResponseEntity<JsonNode> create = TestHttpSupport.post(restTemplate,
                url("/api/mall/orders"),
                TestHttpSupport.map("store_id", store, "address_id", addressId), headers);
        if (create.getStatusCode().value() != 201) {
            throw new AssertionError("create order failed: " + create.getStatusCode() + " "
                    + create.getBody());
        }
        String orderId = create.getBody().path("data").path("id").asText();
        long payable = create.getBody().path("data").path("payable_cents").asLong();
        paySuccess(user, orderId);
        String item1 = jdbcTemplate.queryForObject(
                "SELECT id FROM order_items WHERE order_id = ? AND sku_id = ?",
                String.class, orderId, p1.skuId());
        String item2 = jdbcTemplate.queryForObject(
                "SELECT id FROM order_items WHERE order_id = ? AND sku_id = ?",
                String.class, orderId, p2.skuId());
        return new TwoItemOrder(store, p1, p2, orderId, item1, item2, payable);
    }

    protected record TwoItemOrder(String store, ProductSku product1, ProductSku product2,
                                  String orderId, String item1Id, String item2Id,
                                  long payableCents) {
    }

    protected String refundRequestKey() {
        return "t12-refund-" + UuidV7.nextString();
    }
}
