package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.RefundTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MallRefundIT extends RefundTestBase {

    @Test
    void m09RefundOnlyFull() {
        TestUser user = newUser("m09_ro");
        PaidSetup paid = createPaidOrder(user, "M09 Refund Only", 2500, 1, 10);
        String store = paid.store();
        String orderId = paid.order().orderId();
        String itemId = firstOrderItemId(orderId);
        TestUser ops = newOpsUser(store, "OPS", "m09_ro_ops");
        TestUser approver = newOpsUser(store, "APPROVER", "m09_ro_approver");
        assertEquals(3500L, paid.order().payableCents());
        assertEquals(9L, inventoryOnHand(store, paid.product().skuId()));

        JsonNode orderBefore = ownerOrder(user, orderId).getBody().path("data");
        assertTrue(orderBefore.path("refund_eligible").asBoolean());
        assertEquals(3500L, orderBefore.path("refundable_cents").asLong());
        assertTrue(orderBefore.has("refund_window_ends_at"));
        assertTrue(orderBefore.path("refund_window_ends_at").isNull());
        JsonNode refundableItems = orderBefore.path("refundable_items");
        assertEquals(1, refundableItems.size());
        assertEquals(itemId, refundableItems.get(0).path("order_item_id").asText());
        assertEquals(2500L, refundableItems.get(0).path("refundable_cents").asLong());
        assertEquals(1, refundableItems.get(0).path("quantity").asInt());

        String requestKey = "m09-ro-request-key";
        ResponseEntity<JsonNode> created = requestRefund(user, orderId, requestKey, "REFUND_ONLY",
                "BUYER_REMORSE", "不想要了", itemId);
        assertEquals(202, created.getStatusCode().value(), String.valueOf(created.getBody()));
        JsonNode refund = created.getBody().path("data");
        String refundId = refund.path("id").asText();
        String approvalId = refund.path("approval_id").asText();
        assertEquals(orderId, refund.path("order_id").asText());
        assertEquals(store, refund.path("store_id").asText());
        assertEquals("REFUND_ONLY", refund.path("refund_type").asText());
        assertEquals("PENDING_APPROVAL", refund.path("status").asText());
        assertEquals("BUYER_REMORSE", refund.path("reason_code").asText());
        assertEquals("不想要了", refund.path("reason_text").asText());
        assertEquals(3500L, refund.path("amount_cents").asLong());
        assertEquals(2500L, refund.path("item_refund_cents").asLong());
        assertEquals(1000L, refund.path("freight_refund_cents").asLong());
        assertEquals(user.id(), refund.path("requester_user_id").asText());
        assertFalse(approvalId.isBlank());
        assertEquals(1, refund.path("items").size());
        assertEquals(itemId, refund.path("items").get(0).path("order_item_id").asText());
        assertEquals(2500L, refund.path("items").get(0).path("amount_cents").asLong());
        assertEquals(paid.product().skuId(), refund.path("items").get(0).path("sku_id").asText());
        assertTrue(refund.path("return_order").isNull());

        assertEquals(1, count("SELECT COUNT(*) FROM refunds WHERE id = ? AND amount_cents = 3500 "
                + "AND item_refund_cents = 2500 AND freight_refund_cents = 1000 AND status = 'PENDING_APPROVAL'",
                refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM refund_items WHERE refund_id = ? "
                + "AND order_item_id = ? AND quantity = 1 AND amount_cents = 2500", refundId, itemId));
        Map<String, Object> approvalRow = jdbcTemplate.queryForMap(
                "SELECT * FROM approval_requests WHERE id = ?", approvalId);
        assertEquals("APPROVAL", approvalRow.get("approval_mode"));
        assertEquals("CREATE_REFUND", approvalRow.get("action_type"));
        assertEquals("order", approvalRow.get("biz_type"));
        assertEquals(orderId, approvalRow.get("biz_id"));
        assertEquals(user.id(), approvalRow.get("requester_user_id"));
        assertEquals("PENDING", approvalRow.get("status"));
        String paramsJson = String.valueOf(approvalRow.get("params_json"));
        assertTrue(paramsJson.contains(refundId));
        try {
            assertEquals(3500, objectMapper.readTree(paramsJson).path("amount_cents").asInt());
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'CREATED'", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REFUND_REQUESTED' AND biz_id = ?", store, refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'refund.requested' AND aggregate_id = ?", store, refundId));
        Map<String, Object> requestedPayload = jdbcTemplate.queryForMap(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.refund_id')) AS refund_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.order_id')) AS order_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.refund_type')) AS refund_type, "
                        + "JSON_EXTRACT(payload_json, '$.amount_cents') AS amount_cents "
                        + "FROM outbox_events WHERE store_id = ? AND event_type = 'refund.requested' "
                        + "AND aggregate_id = ?", store, refundId);
        assertEquals(refundId, requestedPayload.get("refund_id"));
        assertEquals(orderId, requestedPayload.get("order_id"));
        assertEquals("REFUND_ONLY", requestedPayload.get("refund_type"));
        assertEquals(3500L, Long.parseLong(String.valueOf(requestedPayload.get("amount_cents"))));

        ResponseEntity<JsonNode> replay = requestRefund(user, orderId, requestKey, "REFUND_ONLY",
                "BUYER_REMORSE", "不想要了", itemId);
        assertEquals(202, replay.getStatusCode().value());
        assertEquals(refundId, replay.getBody().path("data").path("id").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM refunds WHERE order_id = ?", orderId));
        ResponseEntity<JsonNode> conflict = requestRefund(user, orderId, requestKey, "REFUND_ONLY",
                "OTHER", "changed", itemId);
        assertEquals(409, conflict.getStatusCode().value());
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.getBody().path("code").asText());

        JsonNode summaryList = ownerGet(user, "/api/mall/orders?page_size=100")
                .getBody().path("data").path("items");
        JsonNode summary = null;
        for (JsonNode candidate : summaryList) {
            if (orderId.equals(candidate.path("id").asText())) {
                summary = candidate;
            }
        }
        assertNotNull(summary);
        assertFalse(summary.path("refund_eligible").asBoolean());
        assertEquals(0L, summary.path("refundable_cents").asLong());
        assertFalse(summary.has("refundable_items"));
        assertFalse(summary.has("refund_window_ends_at"));

        JsonNode orderPending = ownerOrder(user, orderId).getBody().path("data");
        assertTrue(orderPending.path("has_active_refund").asBoolean());
        assertFalse(orderPending.path("refund_eligible").asBoolean());
        assertEquals(0L, orderPending.path("refundable_cents").asLong());
        assertEquals(0, orderPending.path("refundable_items").size());
        assertEquals(1, orderPending.path("refunds").size());
        assertEquals(refundId, orderPending.path("refunds").get(0).path("id").asText());
        assertEquals(1, orderPending.path("refunds").get(0).path("items").size());

        ResponseEntity<JsonNode> approve = approve(approver, store, approvalId, "m09-ro-approve-key");
        assertEquals(200, approve.getStatusCode().value(), String.valueOf(approve.getBody()));
        Map<String, Object> refundAfterApprove = refundRow(refundId);
        assertEquals("REFUNDING", refundAfterApprove.get("status"));
        String paymentRefundNo = String.valueOf(refundAfterApprove.get("payment_refund_no"));
        assertEquals("MOCKREFUND-" + refundId, paymentRefundNo);
        assertEquals("EXECUTED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, approvalId));
        assertEquals(9L, inventoryOnHand(store, paid.product().skuId()));
        assertEquals(0, refundRestockLogs(refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'refund.approved' AND aggregate_id = ?", store, refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REFUND_APPROVED' AND biz_id = ?", store, refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REFUND_REFUNDING' AND biz_id = ?", store, refundId));

        String callbackId = "m09-ro-refund-cb-" + UuidV7.nextString();
        Instant completedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        SignedCallback callback = signRefundCallback(callbackId, "refund.succeeded", refundId,
                orderId, 3500, paymentRefundNo, "EXT-RO-1", null, completedAt, Instant.now());
        ResponseEntity<JsonNode> callbackResp = sendCallback(callback);
        assertEquals(200, callbackResp.getStatusCode().value(), String.valueOf(callbackResp.getBody()));
        JsonNode ack = callbackResp.getBody().path("data");
        assertTrue(ack.path("received").asBoolean());
        assertFalse(ack.path("duplicate").asBoolean());
        assertEquals("PROCESSED", ack.path("outcome").asText());
        assertEquals(callbackId, ack.path("callback_id").asText());
        assertEquals(orderId, ack.path("order_id").asText());
        assertEquals(refundId, ack.path("refund_id").asText());
        assertEquals("SUCCEEDED", ack.path("refund_status").asText());
        assertEquals("CANCELLED", ack.path("order_status").asText());
        assertTrue(ack.path("payment_id").isNull());
        assertTrue(ack.path("attempt_no").isNull());
        assertTrue(ack.path("payment_status").isNull());
        assertTrue(ack.path("reason").isNull());

        Map<String, Object> refundAfterSuccess = refundRow(refundId);
        assertEquals("SUCCEEDED", refundAfterSuccess.get("status"));
        assertEquals(callbackId, refundAfterSuccess.get("callback_id"));
        assertEquals("EXT-RO-1", refundAfterSuccess.get("external_refund_no"));
        assertNotNull(refundAfterSuccess.get("completed_at"));
        Map<String, Object> orderAfter = jdbcTemplate.queryForMap(
                "SELECT status, cancel_reason, cancelled_at, refunded_cents FROM orders WHERE id = ?",
                orderId);
        assertEquals("CANCELLED", orderAfter.get("status"));
        assertEquals("REFUND_ONLY_FULL", orderAfter.get("cancel_reason"));
        assertNotNull(orderAfter.get("cancelled_at"));
        assertEquals(3500L, ((Number) orderAfter.get("refunded_cents")).longValue());
        assertEquals("SUCCEEDED", jdbcTemplate.queryForObject(
                "SELECT status FROM payments WHERE order_id = ?", String.class, orderId));
        assertEquals(10L, inventoryOnHand(store, paid.product().skuId()));
        assertEquals(1, refundRestockLogs(refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE biz_type = 'REFUND' "
                + "AND biz_id = ? AND change_type = 'REFUND_RESTOCK' AND delta_on_hand = 1 "
                + "AND delta_reserved = 0 AND delta_locked = 0", refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'refund.succeeded' AND aggregate_id = ?", store, refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.cancelled' AND aggregate_id = ?", store, orderId));
        Map<String, Object> succeededPayload = jdbcTemplate.queryForMap(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.refund_id')) AS refund_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.order_id')) AS order_id, "
                        + "JSON_EXTRACT(payload_json, '$.amount_cents') AS amount_cents, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.completed_at')) AS completed_at "
                        + "FROM outbox_events WHERE store_id = ? AND event_type = 'refund.succeeded' "
                        + "AND aggregate_id = ?", store, refundId);
        assertEquals(refundId, succeededPayload.get("refund_id"));
        assertEquals(orderId, succeededPayload.get("order_id"));
        assertEquals(3500L, Long.parseLong(String.valueOf(succeededPayload.get("amount_cents"))));
        assertTrue(String.valueOf(succeededPayload.get("completed_at")).endsWith("Z"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REFUND_SUCCEEDED' AND biz_id = ?", store, refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ORDER_CANCELLED' AND biz_id = ?", store, orderId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REFUND_RESTOCKED' AND biz_id = ?", store, refundId));

        JsonNode orderFinal = ownerOrder(user, orderId).getBody().path("data");
        assertEquals("CANCELLED", orderFinal.path("status").asText());
        assertFalse(orderFinal.path("has_active_refund").asBoolean());
        assertFalse(orderFinal.path("refund_eligible").asBoolean());
        assertEquals(0L, orderFinal.path("refundable_cents").asLong());

        ResponseEntity<JsonNode> duplicate = sendCallback(callback);
        assertEquals(200, duplicate.getStatusCode().value());
        assertTrue(duplicate.getBody().path("data").path("duplicate").asBoolean());
        assertEquals("DUPLICATE", duplicate.getBody().path("data").path("outcome").asText());
        assertEquals(1, refundRestockLogs(refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'refund.succeeded' AND aggregate_id = ?", store, refundId));
        assertEquals(3500L, ((Number) jdbcTemplate.queryForMap(
                "SELECT refunded_cents FROM orders WHERE id = ?", orderId).get("refunded_cents")).longValue());

        JsonNode ownerRefund = getOwnerRefund(user, refundId).getBody().path("data");
        assertEquals("SUCCEEDED", ownerRefund.path("status").asText());
        assertEquals(paymentRefundNo, ownerRefund.path("payment_refund_no").asText());
        assertEquals("EXT-RO-1", ownerRefund.path("external_refund_no").asText());
        assertFalse(ownerRefund.path("completed_at").isNull());
        assertEquals(1, ownerRefund.path("items").size());
        assertTrue(ownerRefund.path("return_order").isNull());
        assertEquals(200, getOpsRefund(ops, store, refundId).getStatusCode().value());
        ResponseEntity<JsonNode> opsList = listOpsRefunds(approver, store,
                "?status=SUCCEEDED&refund_type=REFUND_ONLY&sort=-created_at&page=1&page_size=10");
        assertEquals(200, opsList.getStatusCode().value(), String.valueOf(opsList.getBody()));
        assertEquals(1, opsList.getBody().path("data").path("total").asInt());
        assertEquals(refundId, opsList.getBody().path("data").path("items").get(0).path("id").asText());
    }

    @Test
    void m09ReturnInspectionPricingAndCallback() {
        TestUser user = newUser("m09_return");
        TwoItemOrder setup = createPaidTwoItemOrder(user, "M09 Return", 2500, 2000, 1, 10);
        setRefundConfig(setup.store(), 7, 10000);
        String store = setup.store();
        String orderId = setup.orderId();
        TestUser ops = newOpsUser(store, "OPS", "m09_return_ops");
        TestUser approver = newOpsUser(store, "APPROVER", "m09_return_approver");
        TestUser cs = newOpsUser(store, "CS", "m09_return_cs");

        assertEquals(200, shipOrder(ops, store, orderId, "m09-ret-ship-key", null)
                .getStatusCode().value());
        Instant deliveredAt = Instant.now().plusSeconds(20).truncatedTo(ChronoUnit.MILLIS);
        String trackingNo = jdbcTemplate.queryForObject(
                "SELECT tracking_no FROM logistics WHERE order_id = ?", String.class, orderId);
        ResponseEntity<JsonNode> delivered = sendLogisticsCallback(logisticsCallback(
                "m09-ret-deliver-" + UuidV7.nextString(), "logistics.delivered", trackingNo,
                deliveredAt, null));
        assertEquals(200, delivered.getStatusCode().value(), String.valueOf(delivered.getBody()));
        assertEquals("DELIVERED", delivered.getBody().path("data").path("order_status").asText());

        JsonNode detailBefore = ownerOrder(user, orderId).getBody().path("data");
        assertTrue(detailBefore.path("refund_eligible").asBoolean());
        assertFalse(detailBefore.path("refund_window_ends_at").isNull());
        assertEquals(LocalDateTime.ofInstant(deliveredAt, ZoneOffset.UTC)
                        .plusDays(7),
                LocalDateTime.parse(detailBefore.path("refund_window_ends_at").asText()));
        assertEquals(2, detailBefore.path("refundable_items").size());
        assertEquals(5500L, detailBefore.path("refundable_cents").asLong());

        ResponseEntity<JsonNode> created = requestRefund(user, orderId, "m09-ret-req-key",
                "RETURN_REFUND", "MERCHANT_FAULT", "质量问题", setup.item1Id());
        assertEquals(202, created.getStatusCode().value(), String.valueOf(created.getBody()));
        JsonNode refund = created.getBody().path("data");
        String refundId = refund.path("id").asText();
        String approvalId = refund.path("approval_id").asText();
        assertEquals(2500L, refund.path("item_refund_cents").asLong());
        assertEquals(1000L, refund.path("freight_refund_cents").asLong());
        assertEquals(3500L, refund.path("amount_cents").asLong());

        JsonNode detailPending = ownerOrder(user, orderId).getBody().path("data");
        assertEquals(1, detailPending.path("refundable_items").size());
        assertEquals(setup.item2Id(),
                detailPending.path("refundable_items").get(0).path("order_item_id").asText());
        assertEquals(2000L, detailPending.path("refundable_cents").asLong());

        assertEquals(200, approve(approver, store, approvalId, "m09-ret-approve-key")
                .getStatusCode().value());
        assertEquals("AWAITING_RETURN", refundRow(refundId).get("status"));
        assertEquals("CREATED", jdbcTemplate.queryForObject(
                "SELECT status FROM return_orders WHERE refund_id = ?", String.class, refundId));
        assertEquals(9L, inventoryOnHand(store, setup.product1().skuId()));
        assertEquals(9L, inventoryOnHand(store, setup.product2().skuId()));

        assertEquals(400, submitReturnShipment(user, refundId, "m09-ret-ship-bad", "  ")
                .getStatusCode().value());
        TestUser other = newUser("m09_return_other");
        assertEquals(404, submitReturnShipment(other, refundId, "m09-ret-ship-other", "RT-OTHER")
                .getStatusCode().value());
        String shipKey = "m09-ret-ship-key-1";
        ResponseEntity<JsonNode> shipped = submitReturnShipment(user, refundId, shipKey,
                "  RET-TRACK-1  ");
        assertEquals(200, shipped.getStatusCode().value(), String.valueOf(shipped.getBody()));
        JsonNode returnOrder = shipped.getBody().path("data");
        String returnOrderId = returnOrder.path("id").asText();
        assertEquals(refundId, returnOrder.path("refund_id").asText());
        assertEquals("IN_TRANSIT", returnOrder.path("status").asText());
        assertEquals("RET-TRACK-1", returnOrder.path("tracking_no").asText());
        assertFalse(returnOrder.path("shipped_at").isNull());
        ResponseEntity<JsonNode> shipReplay = submitReturnShipment(user, refundId, shipKey,
                "RET-TRACK-1");
        assertEquals(200, shipReplay.getStatusCode().value());
        assertEquals(returnOrderId, shipReplay.getBody().path("data").path("id").asText());
        assertEquals(409, submitReturnShipment(user, refundId, "m09-ret-ship-key-2", "RET-TRACK-1")
                .getStatusCode().value());
        assertEquals("REFUND_STATE_CONFLICT",
                submitReturnShipment(user, refundId, "m09-ret-ship-key-3", "RET-TRACK-1")
                        .getBody().path("code").asText());
        assertEquals(409, cancelRefund(user, refundId, "m09-ret-cancel-key").getStatusCode().value());
        assertEquals("REFUND_STATE_CONFLICT",
                cancelRefund(user, refundId, "m09-ret-cancel-key-2").getBody().path("code").asText());
        assertEquals("AWAITING_RETURN", refundRow(refundId).get("status"));

        String receivedKey = "m09-ret-received-key";
        ResponseEntity<JsonNode> received = opsReturnReceived(cs, store, refundId, receivedKey);
        assertEquals(200, received.getStatusCode().value(), String.valueOf(received.getBody()));
        assertEquals("INSPECTING", received.getBody().path("data").path("status").asText());
        assertFalse(received.getBody().path("data").path("received_at").isNull());
        assertEquals("INSPECTING", refundRow(refundId).get("status"));
        assertEquals(200, opsReturnReceived(cs, store, refundId, receivedKey).getStatusCode().value());
        ResponseEntity<JsonNode> receivedAgain = opsReturnReceived(cs, store, refundId,
                "m09-ret-received-key-2");
        assertEquals(409, receivedAgain.getStatusCode().value());
        assertEquals("REFUND_STATE_CONFLICT", receivedAgain.getBody().path("code").asText());

        assertEquals(400, opsInspection(ops, store, refundId, "m09-ret-insp-bad-1", "PASS", "   ",
                null).getStatusCode().value());
        assertEquals(400, opsInspection(ops, store, refundId, "m09-ret-insp-bad-2", "PASS",
                "x".repeat(2001), null).getStatusCode().value());
        assertEquals(400, opsInspection(ops, store, refundId, "m09-ret-insp-bad-3", "MAYBE", "ok",
                null).getStatusCode().value());
        assertEquals(403, opsInspection(cs, store, refundId, "m09-ret-insp-cs", "PASS", "ok", null)
                .getStatusCode().value());
        assertEquals(403, opsInspection(approver, store, refundId, "m09-ret-insp-appr", "PASS", "ok",
                null).getStatusCode().value());

        String inspectKey = "m09-ret-insp-pass-key";
        ResponseEntity<JsonNode> inspectPass = opsInspection(ops, store, refundId, inspectKey, "PASS",
                "  质检通过  ", Map.of("photos", java.util.List.of("https://img.example/1.png")));
        assertEquals(200, inspectPass.getStatusCode().value(), String.valueOf(inspectPass.getBody()));
        JsonNode inspected = inspectPass.getBody().path("data");
        assertEquals("REFUNDING", inspected.path("status").asText());
        assertEquals("PASSED", inspected.path("return_order").path("status").asText());
        assertEquals("PASS", inspected.path("return_order").path("inspection_result").asText());
        assertEquals("质检通过", inspected.path("return_order").path("notes").asText());
        assertEquals(ops.id(), inspected.path("return_order").path("inspected_by").asText());
        assertFalse(inspected.path("return_order").path("inspected_at").isNull());
        String paymentRefundNo = refundRow(refundId).get("payment_refund_no").toString();
        assertEquals("MOCKREFUND-" + refundId, paymentRefundNo);
        assertEquals(10L, inventoryOnHand(store, setup.product1().skuId()));
        assertEquals(9L, inventoryOnHand(store, setup.product2().skuId()));
        assertEquals(1, refundRestockLogs(refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE biz_type = 'REFUND' "
                + "AND biz_id = ? AND change_type = 'REFUND_RESTOCK' AND sku_id = ? "
                + "AND delta_on_hand = 1", refundId, setup.product1().skuId()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'return.inspection.updated' AND aggregate_id = ?",
                store, returnOrderId));
        Map<String, Object> inspectionPayload = jdbcTemplate.queryForMap(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.refund_id')) AS refund_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.return_order_id')) AS return_order_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.inspection_result')) AS inspection_result "
                        + "FROM outbox_events WHERE store_id = ? AND event_type = 'return.inspection.updated' "
                        + "AND aggregate_id = ?", store, returnOrderId);
        assertEquals(refundId, inspectionPayload.get("refund_id"));
        assertEquals(returnOrderId, inspectionPayload.get("return_order_id"));
        assertEquals("PASS", inspectionPayload.get("inspection_result"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REFUND_RESTOCKED' AND biz_id = ?", store, refundId));
        ResponseEntity<JsonNode> inspectReplay = opsInspection(ops, store, refundId, inspectKey,
                "PASS", "质检通过", Map.of("photos", java.util.List.of("https://img.example/1.png")));
        assertEquals(200, inspectReplay.getStatusCode().value());
        assertEquals("REFUNDING", inspectReplay.getBody().path("data").path("status").asText());
        assertEquals(1, refundRestockLogs(refundId));
        ResponseEntity<JsonNode> inspectAgain = opsInspection(ops, store, refundId,
                "m09-ret-insp-again", "PASS", "再次质检", null);
        assertEquals(409, inspectAgain.getStatusCode().value());
        assertEquals("REFUND_STATE_CONFLICT", inspectAgain.getBody().path("code").asText());
        assertEquals("REFUNDING", refundRow(refundId).get("status"));

        String callbackId = "m09-ret-cb-" + UuidV7.nextString();
        ResponseEntity<JsonNode> callback = sendCallback(signRefundCallback(callbackId,
                "refund.succeeded", refundId, orderId, 3500, paymentRefundNo, "EXT-RET-1", null,
                Instant.now(), Instant.now()));
        assertEquals(200, callback.getStatusCode().value(), String.valueOf(callback.getBody()));
        assertEquals("PROCESSED", callback.getBody().path("data").path("outcome").asText());
        assertEquals("SUCCEEDED", callback.getBody().path("data").path("refund_status").asText());
        assertEquals("DELIVERED", callback.getBody().path("data").path("order_status").asText());
        assertEquals("SUCCEEDED", refundRow(refundId).get("status"));
        Map<String, Object> orderAfter = jdbcTemplate.queryForMap(
                "SELECT status, refunded_cents FROM orders WHERE id = ?", orderId);
        assertEquals("DELIVERED", orderAfter.get("status"));
        assertEquals(3500L, ((Number) orderAfter.get("refunded_cents")).longValue());
        assertEquals(10L, inventoryOnHand(store, setup.product1().skuId()));
        assertEquals(9L, inventoryOnHand(store, setup.product2().skuId()));
        assertEquals(1, refundRestockLogs(refundId));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.cancelled' AND aggregate_id = ?", store, orderId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'refund.succeeded' AND aggregate_id = ?", store, refundId));
        assertEquals("SUCCEEDED", jdbcTemplate.queryForObject(
                "SELECT status FROM payments WHERE order_id = ?", String.class, orderId));

        // Second partial return item has no remaining freight budget.
        ResponseEntity<JsonNode> secondReq = requestRefund(user, orderId, "m09-ret-req2-key",
                "RETURN_REFUND", "BUYER_REMORSE", "第二件", setup.item2Id());
        assertEquals(202, secondReq.getStatusCode().value(), String.valueOf(secondReq.getBody()));
        JsonNode second = secondReq.getBody().path("data");
        assertEquals(2000L, second.path("item_refund_cents").asLong());
        assertEquals(0L, second.path("freight_refund_cents").asLong());
        assertEquals(2000L, second.path("amount_cents").asLong());
        assertEquals(200, cancelRefund(user, second.path("id").asText(), "m09-ret-cancel-second")
                .getStatusCode().value());
    }

    @Test
    void m09CompensationNoStockChange() {
        TestUser user = newUser("m09_comp");
        ShippedSetup shipped = createShippedOrder(user, "M09 Compensation", 2500, 1, 10);
        setRefundConfig(shipped.store(), 7, 500);
        String store = shipped.store();
        String orderId = shipped.order().orderId();
        TestUser cs = newOpsUser(store, "CS", "m09_comp_cs");
        TestUser approver = newOpsUser(store, "APPROVER", "m09_comp_approver");
        assertEquals(9L, inventoryOnHand(store, shipped.product().skuId()));
        assertEquals("SHIPPED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, orderId));

        ResponseEntity<JsonNode> tooLarge = proposeCompensation(cs, store, "m09-comp-key-big",
                orderId, 501, "GOODWILL");
        assertEquals(422, tooLarge.getStatusCode().value(),
                String.valueOf(tooLarge.getBody()));
        assertEquals("REFUND_AMOUNT_EXCEEDED", tooLarge.getBody().path("code").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM refunds WHERE order_id = ?", orderId));
        assertEquals(0, count("SELECT COUNT(*) FROM approval_requests WHERE biz_id = ?", orderId));
        assertEquals(403, proposeCompensation(approver, store, "m09-comp-key-appr", orderId, 100,
                "GOODWILL").getStatusCode().value());

        ResponseEntity<JsonNode> proposed = proposeCompensation(cs, store, "m09-comp-key-1",
                orderId, 500, "GOODWILL");
        assertEquals(202, proposed.getStatusCode().value(), String.valueOf(proposed.getBody()));
        String approvalId = proposed.getBody().path("data").path("approval_id").asText();
        Map<String, Object> refundRow = jdbcTemplate.queryForMap(
                "SELECT id, approval_id, refund_type, status, amount_cents, item_refund_cents, "
                        + "freight_refund_cents FROM refunds WHERE approval_id = ?", approvalId);
        String refundId = String.valueOf(refundRow.get("id"));
        assertEquals("COMPENSATION", refundRow.get("refund_type"));
        assertEquals("PENDING_APPROVAL", refundRow.get("status"));
        assertEquals(500L, ((Number) refundRow.get("amount_cents")).longValue());
        assertEquals(0L, ((Number) refundRow.get("item_refund_cents")).longValue());
        assertEquals(0L, ((Number) refundRow.get("freight_refund_cents")).longValue());
        Map<String, Object> approvalRow = jdbcTemplate.queryForMap(
                "SELECT action_type, requester_user_id, status FROM approval_requests WHERE id = ?",
                approvalId);
        assertEquals("CREATE_COMPENSATION", approvalRow.get("action_type"));
        assertEquals(cs.id(), approvalRow.get("requester_user_id"));
        assertEquals("PENDING", approvalRow.get("status"));

        JsonNode detailPending = ownerOrder(user, orderId).getBody().path("data");
        assertEquals(3000L, detailPending.path("refundable_cents").asLong());
        assertEquals(1, detailPending.path("refunds").size());
        assertEquals(0, detailPending.path("refunds").get(0).path("items").size());

        assertEquals(200, approve(approver, store, approvalId, "m09-comp-approve-key")
                .getStatusCode().value());
        assertEquals("REFUNDING", refundRow(refundId).get("status"));
        String paymentRefundNo = String.valueOf(refundRow(refundId).get("payment_refund_no"));
        assertEquals("MOCKREFUND-" + refundId, paymentRefundNo);
        assertEquals(0, count("SELECT COUNT(*) FROM return_orders WHERE refund_id = ?", refundId));
        assertEquals(0, refundRestockLogs(refundId));
        assertEquals(9L, inventoryOnHand(store, shipped.product().skuId()));

        String callbackId = "m09-comp-cb-" + UuidV7.nextString();
        ResponseEntity<JsonNode> callback = sendCallback(signRefundCallback(callbackId,
                "refund.succeeded", refundId, orderId, 500, paymentRefundNo, "EXT-COMP-1", null,
                Instant.now(), Instant.now()));
        assertEquals(200, callback.getStatusCode().value(), String.valueOf(callback.getBody()));
        assertEquals("PROCESSED", callback.getBody().path("data").path("outcome").asText());
        assertEquals("SUCCEEDED", callback.getBody().path("data").path("refund_status").asText());
        assertEquals("SHIPPED", callback.getBody().path("data").path("order_status").asText());
        Map<String, Object> orderAfter = jdbcTemplate.queryForMap(
                "SELECT status, refunded_cents FROM orders WHERE id = ?", orderId);
        assertEquals("SHIPPED", orderAfter.get("status"));
        assertEquals(500L, ((Number) orderAfter.get("refunded_cents")).longValue());
        assertEquals(9L, inventoryOnHand(store, shipped.product().skuId()));
        assertEquals(0, refundRestockLogs(refundId));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.cancelled' AND aggregate_id = ?", store, orderId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'refund.succeeded' AND aggregate_id = ?", store, refundId));
        assertEquals("SUCCEEDED", jdbcTemplate.queryForObject(
                "SELECT status FROM payments WHERE order_id = ?", String.class, orderId));
        JsonNode detailFinal = ownerOrder(user, orderId).getBody().path("data");
        assertEquals("SHIPPED", detailFinal.path("status").asText());
        assertEquals(3000L, detailFinal.path("refundable_cents").asLong());
        assertEquals("SUCCEEDED", detailFinal.path("refunds").get(0).path("status").asText());
    }

    @Test
    void m09RepeatNoDoubleRefundOrRestock() {
        TestUser user = newUser("m09_repeat");
        PaidSetup paid = createPaidOrder(user, "M09 Repeat", 2500, 1, 10);
        String store = paid.store();
        String orderId = paid.order().orderId();
        String itemId = firstOrderItemId(orderId);
        TestUser approver = newOpsUser(store, "APPROVER", "m09_repeat_approver");
        ResponseEntity<JsonNode> created = requestRefund(user, orderId, "m09-repeat-req-key",
                "REFUND_ONLY", "BUYER_REMORSE", null, itemId);
        assertEquals(202, created.getStatusCode().value(), String.valueOf(created.getBody()));
        String refundId = created.getBody().path("data").path("id").asText();
        String approvalId = created.getBody().path("data").path("approval_id").asText();
        assertEquals(200, approve(approver, store, approvalId, "m09-repeat-approve-key")
                .getStatusCode().value());
        String paymentRefundNo = String.valueOf(refundRow(refundId).get("payment_refund_no"));
        String callbackId = "m09-repeat-cb-" + UuidV7.nextString();
        Instant completedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        SignedCallback callback = signRefundCallback(callbackId, "refund.succeeded", refundId,
                orderId, 3500, paymentRefundNo, "EXT-REP-1", null, completedAt, Instant.now());

        ResponseEntity<JsonNode> first = sendCallback(callback);
        ResponseEntity<JsonNode> duplicate = sendCallback(callback);
        assertEquals("PROCESSED", first.getBody().path("data").path("outcome").asText());
        assertEquals("DUPLICATE", duplicate.getBody().path("data").path("outcome").asText());
        assertTrue(duplicate.getBody().path("data").path("duplicate").asBoolean());
        assertEquals("SUCCEEDED", refundRow(refundId).get("status"));
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, orderId));
        assertEquals(3500L, ((Number) jdbcTemplate.queryForMap(
                "SELECT refunded_cents FROM orders WHERE id = ?", orderId).get("refunded_cents"))
                .longValue());
        assertEquals(10L, inventoryOnHand(store, paid.product().skuId()));
        assertEquals(1, refundRestockLogs(refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'refund.succeeded' AND aggregate_id = ?", store, refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.cancelled' AND aggregate_id = ?", store, orderId));

        ResponseEntity<JsonNode> differentCallback = sendCallback(signRefundCallback(
                "m09-repeat-cb-other-" + UuidV7.nextString(), "refund.succeeded", refundId,
                orderId, 3500, paymentRefundNo, "EXT-REP-1", null, completedAt, Instant.now()));
        assertEquals(200, differentCallback.getStatusCode().value());
        assertEquals("REFUND_EXCEPTION",
                differentCallback.getBody().path("data").path("outcome").asText());
        assertEquals("SUCCEEDED", differentCallback.getBody().path("data").path("refund_status").asText());
        ResponseEntity<JsonNode> failureAfterSuccess = sendCallback(signRefundCallback(
                "m09-repeat-cb-fail-" + UuidV7.nextString(), "refund.failed", refundId,
                orderId, 3500, paymentRefundNo, null, "LATE_FAIL", null, Instant.now()));
        assertEquals("REFUND_EXCEPTION",
                failureAfterSuccess.getBody().path("data").path("outcome").asText());
        assertEquals("SUCCEEDED", refundRow(refundId).get("status"));
        assertEquals(10L, inventoryOnHand(store, paid.product().skuId()));
        assertEquals(1, refundRestockLogs(refundId));
        assertEquals(3500L, ((Number) jdbcTemplate.queryForMap(
                "SELECT refunded_cents FROM orders WHERE id = ?", orderId).get("refunded_cents"))
                .longValue());
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REFUND_SUCCEEDED' AND biz_id = ?", store, refundId));
    }
}
