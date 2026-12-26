package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.Batch2TestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestPropertySource(properties = "shopops.test.mock-action-handlers=false")
class OrderAnomalyIT extends Batch2TestBase {

    @Test
    void scanDetectsSixTypesDedupesAndIsolatesStore() {
        TestUser admin = newDirectUser("oa_admin", "管理员");
        String store = newStore(admin, "Anomaly Scan Store");
        TestUser ops = newMember(store, "oa_ops", "OPS", "运营");
        TestUser cs = newMember(store, "oa_cs", "CS", "客服");
        TestUser buyer = newDirectUser("oa_buyer", "买家");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).withNano(0);

        String lateOrder = insertOrderRaw(store, buyer.id(), "PAID", now.minusHours(52),
                now.minusHours(50), null, null, null, null, 1000, 0, 0, 1000, 0);
        insertOrderItemRaw(store, lateOrder, 1000, 1, 1000, 0, 1000);

        String stalledOrder = insertOrderRaw(store, buyer.id(), "SHIPPED", now.minusHours(82),
                now.minusHours(82), now.minusHours(80), null, null, null, 2000, 0, 0, 2000, 0);
        insertOrderItemRaw(store, stalledOrder, 2000, 1, 2000, 0, 2000);
        insertLogisticsRaw(store, stalledOrder, "IN_TRANSIT", "TRK-" + UuidV7.nextString().substring(0, 12),
                now.minusHours(80), now.minusHours(82));

        String amountOrder = insertOrderRaw(store, buyer.id(), "PENDING_PAYMENT", now.minusHours(1),
                null, null, null, null, null, 1000, 0, 0, 900, 0);
        insertOrderItemRaw(store, amountOrder, 1000, 1, 1000, 0, 1000);

        String stateOrder = insertOrderRaw(store, buyer.id(), "PENDING_PAYMENT", now.minusHours(2),
                null, null, null, null, null, 1000, 0, 0, 1000, 0);
        insertOrderItemRaw(store, stateOrder, 1000, 1, 1000, 0, 1000);
        insertPaymentRaw(store, stateOrder, buyer.id(), "SUCCEEDED", 1000, 1);

        String paymentOrder = insertOrderRaw(store, buyer.id(), "PENDING_PAYMENT", now.minusHours(3),
                null, null, null, null, null, 1000, 0, 0, 1000, 0);
        insertOrderItemRaw(store, paymentOrder, 1000, 1, 1000, 0, 1000);
        insertPaymentRaw(store, paymentOrder, buyer.id(), "FAILED", 1000, 1);

        String refundOrder1 = insertOrderRaw(store, buyer.id(), "COMPLETED", now.minusHours(3),
                now.minusHours(1), now.minusHours(2), now.minusHours(2), now.minusMinutes(90), null,
                0, 0, 0, 0, 0);
        insertPaymentRaw(store, refundOrder1, buyer.id(), "SUCCEEDED", 0, 1);
        insertRefundSucceededRaw(store, refundOrder1, buyer.id(), 50000, now.minusMinutes(30));
        for (int i = 0; i < 4; i++) {
            String order = insertOrderRaw(store, buyer.id(), "COMPLETED", now.minusHours(3),
                    now.minusHours(1), now.minusHours(2), now.minusHours(2), now.minusMinutes(90),
                    null, 0, 0, 0, 0, 0);
            insertPaymentRaw(store, order, buyer.id(), "SUCCEEDED", 0, 1);
            if (i == 0) {
                insertRefundSucceededRaw(store, order, buyer.id(), 50000, now.minusMinutes(20));
            }
        }

        ResponseEntity<JsonNode> scanOrder = opsPost(store, ops,
                "/api/ops/order-anomalies/scan", Map.of("scope", "ORDER"));
        assertEquals(202, scanOrder.getStatusCode().value(), String.valueOf(scanOrder.getBody()));
        assertEquals("ACCEPTED", scanOrder.getBody().path("data").path("status").asText());
        assertFalse(scanOrder.getBody().path("data").path("id").asText().isBlank());

        assertEquals(5, countRows("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ?", store));
        Set<String> types = new HashSet<>(jdbcTemplate.queryForList(
                "SELECT anomaly_type FROM anomaly_tickets WHERE store_id = ?", String.class, store));
        assertEquals(Set.of("LATE_SHIPMENT", "LOGISTICS_STALLED", "AMOUNT_MISMATCH",
                "STATE_INCONSISTENCY", "PAYMENT_EXCEPTION"), types);
        assertEquals("HIGH", ticketColumn(store, "LATE_SHIPMENT", "risk_level"));
        assertEquals("P1", ticketColumn(store, "LATE_SHIPMENT", "priority"));
        assertEquals(lateOrder, ticketColumn(store, "LATE_SHIPMENT", "order_id"));
        assertEquals("HIGH", ticketColumn(store, "LOGISTICS_STALLED", "risk_level"));
        assertEquals(stalledOrder, ticketColumn(store, "LOGISTICS_STALLED", "order_id"));
        assertEquals("HIGH", ticketColumn(store, "PAYMENT_EXCEPTION", "risk_level"));
        assertEquals(paymentOrder, ticketColumn(store, "PAYMENT_EXCEPTION", "order_id"));
        assertEquals("LOW", ticketColumn(store, "AMOUNT_MISMATCH", "risk_level"));
        assertEquals("P3", ticketColumn(store, "AMOUNT_MISMATCH", "priority"));
        assertEquals(amountOrder, ticketColumn(store, "AMOUNT_MISMATCH", "order_id"));
        assertEquals("LOW", ticketColumn(store, "STATE_INCONSISTENCY", "risk_level"));
        assertEquals(stateOrder, ticketColumn(store, "STATE_INCONSISTENCY", "order_id"));
        String evidenceJson = jdbcTemplate.queryForObject(
                "SELECT evidence_json FROM anomaly_tickets WHERE store_id = ? "
                        + "AND anomaly_type = 'LATE_SHIPMENT'", String.class, store);
        assertTrue(evidenceJson.contains("calculated_at"));
        assertTrue(evidenceJson.contains("threshold_version"));
        assertTrue(evidenceJson.contains("elapsed_hours"));
        assertEquals(5, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'anomaly.detected'", store));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ANOMALY_SCAN_EXECUTED'", store));
        assertEquals(5, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ANOMALY_DETECTED'", store));

        ResponseEntity<JsonNode> repeat = opsPost(store, ops, "/api/ops/order-anomalies/scan", Map.of("scope", "ORDER"));
        assertEquals(202, repeat.getStatusCode().value());
        assertEquals(5, countRows("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ?", store));
        assertEquals(5, countRows("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? "
                + "AND active_key IS NOT NULL", store));
        assertEquals(5, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'anomaly.detected'", store));

        ResponseEntity<JsonNode> scanStore = opsPost(store, ops,
                "/api/ops/order-anomalies/scan", Map.of("scope", "STORE"));
        assertEquals(202, scanStore.getStatusCode().value());
        assertEquals(6, countRows("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ?", store));
        Map<String, Object> refundTicket = jdbcTemplate.queryForMap(
                "SELECT id, scope_type, scope_id, order_id, risk_level, priority, evidence_json "
                        + "FROM anomaly_tickets WHERE store_id = ? AND anomaly_type = 'REFUND_SURGE'",
                store);
        assertEquals("STORE", refundTicket.get("scope_type"));
        assertEquals(store, refundTicket.get("scope_id"));
        assertEquals(null, refundTicket.get("order_id"));
        assertEquals("MEDIUM", refundTicket.get("risk_level"));
        assertEquals("P2", refundTicket.get("priority"));
        String refundEvidence = String.valueOf(refundTicket.get("evidence_json"));
        assertTrue(refundEvidence.contains("\"paid_orders\": 5"));
        assertTrue(refundEvidence.contains("\"refunded_orders\": 2"));
        assertTrue(refundEvidence.contains("refund_rate"));

        String categoryId = newCategory("anomalyproduct");
        ProductFixture product = createProduct(store, ops, categoryId, "spu_oaproduct",
                "异常商品", 1000, 400);
        jdbcTemplate.update("UPDATE products SET status = 'ONLINE' WHERE id = ?", product.productId());
        jdbcTemplate.update("DELETE FROM inventory WHERE store_id = ? AND sku_id = ?",
                store, product.skuId());
        ResponseEntity<JsonNode> scanProduct = opsPost(store, ops,
                "/api/ops/order-anomalies/scan", Map.of("scope", "PRODUCT"));
        assertEquals(202, scanProduct.getStatusCode().value());
        assertEquals(7, countRows("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ?", store));
        assertEquals(1, countRows("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? "
                + "AND anomaly_type = 'STATE_INCONSISTENCY' AND scope_type = 'PRODUCT' "
                + "AND scope_id = ?", store, product.productId()));
        assertEquals(400, opsPost(store, ops, "/api/ops/order-anomalies/scan",
                Map.of("scope", "BAD")).getStatusCode().value());

        JsonNode lateList = opsGet(store, cs,
                "/api/ops/order-anomalies?anomaly_type=LATE_SHIPMENT").getBody().path("data");
        assertEquals(1, lateList.path("total").asInt());
        assertEquals(lateOrder, lateList.path("items").get(0).path("order_id").asText());
        assertEquals(3, opsGet(store, ops,
                "/api/ops/order-anomalies?risk_level=HIGH&status=OPEN").getBody()
                .path("data").path("total").asInt());
        assertEquals(3, opsGet(store, ops,
                "/api/ops/order-anomalies?priority=P1").getBody().path("data").path("total").asInt());
        assertEquals(7, opsGet(store, ops, "/api/ops/order-anomalies?status=OPEN&sort=created_at")
                .getBody().path("data").path("total").asInt());
        assertEquals(0, opsGet(store, ops,
                "/api/ops/order-anomalies?from=2020-01-01T00:00:00Z&to=2020-01-02T00:00:00Z")
                .getBody().path("data").path("total").asInt());
        assertEquals(400, opsGet(store, ops, "/api/ops/order-anomalies?anomaly_type=BAD")
                .getStatusCode().value());

        String lateTicketId = jdbcTemplate.queryForObject(
                "SELECT id FROM anomaly_tickets WHERE store_id = ? AND anomaly_type = 'LATE_SHIPMENT'",
                String.class, store);
        JsonNode detail = opsGet(store, cs, "/api/ops/order-anomalies/" + lateTicketId)
                .getBody().path("data");
        assertEquals("LATE_SHIPMENT", detail.path("anomaly_type").asText());
        assertTrue(detail.path("evidence_json").isObject());
        assertTrue(detail.path("plan_json").isNull());
        assertEquals(0, detail.path("actions").size());

        TestUser otherAdmin = newDirectUser("oa_other", "其他管理员");
        String otherStore = newStore(otherAdmin, "Other Anomaly Store");
        assertEquals(0, opsGet(otherStore, otherAdmin, "/api/ops/order-anomalies").getBody()
                .path("data").path("total").asInt());
        ResponseEntity<JsonNode> crossDetail = opsGet(otherStore, otherAdmin,
                "/api/ops/order-anomalies/" + lateTicketId);
        assertEquals(403, crossDetail.getStatusCode().value(), String.valueOf(crossDetail.getBody()));
        assertEquals("CROSS_STORE_ACCESS", crossDetail.getBody().path("code").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'CROSS_STORE_ACCESS_DENIED'", store));
    }

    @Test
    void ticketLifecycleDirectActionsConfirmationHandlersAndAuditQuery() {
        TestUser admin = newDirectUser("oal_admin", "管理员");
        String store = newStore(admin, "Anomaly Lifecycle Store");
        TestUser ops = newMember(store, "oal_ops", "OPS", "运营");
        TestUser cs = newMember(store, "oal_cs", "CS", "客服");
        TestUser approver = newMember(store, "oal_appr", "APPROVER", "审批人");
        TestUser buyer = newDirectUser("oal_buyer", "买家");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).withNano(0);
        String order1 = insertOrderRaw(store, buyer.id(), "PENDING_PAYMENT", now.minusHours(1),
                null, null, null, null, null, 1000, 0, 0, 1000, 0);
        insertOrderItemRaw(store, order1, 1000, 1, 1000, 0, 1000);
        insertPaymentRaw(store, order1, buyer.id(), "FAILED", 1000, 1);
        String order2 = insertOrderRaw(store, buyer.id(), "PENDING_PAYMENT", now.minusHours(2),
                null, null, null, null, null, 1000, 0, 0, 1000, 0);
        insertOrderItemRaw(store, order2, 1000, 1, 1000, 0, 1000);
        insertPaymentRaw(store, order2, buyer.id(), "FAILED", 1000, 1);

        ResponseEntity<JsonNode> scan = opsPost(store, ops,
                "/api/ops/order-anomalies/scan", Map.of("scope", "ORDER"));
        assertEquals(202, scan.getStatusCode().value(), String.valueOf(scan.getBody()));
        String ticket1 = ticketIdByOrder(store, order1);
        String ticket2 = ticketIdByOrder(store, order2);

        ResponseEntity<JsonNode> ack = opsPost(store, ops,
                "/api/ops/order-anomalies/" + ticket1 + "/ack", null);
        assertEquals(200, ack.getStatusCode().value(), String.valueOf(ack.getBody()));
        assertEquals("ANALYZING", ack.getBody().path("data").path("status").asText());
        assertEquals(1L, ack.getBody().path("data").path("version").asLong());
        ResponseEntity<JsonNode> ackAgain = opsPost(store, ops,
                "/api/ops/order-anomalies/" + ticket1 + "/ack", null);
        assertEquals(200, ackAgain.getStatusCode().value());
        assertEquals(1L, ackAgain.getBody().path("data").path("version").asLong());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ANOMALY_ACKNOWLEDGED' AND biz_id = ?", store, ticket1));
        assertEquals(403, opsPost(store, cs, "/api/ops/order-anomalies/" + ticket1 + "/ack",
                null).getStatusCode().value());

        ResponseEntity<JsonNode> plan = opsPost(store, ops,
                "/api/ops/order-anomalies/" + ticket1 + "/plan",
                Map.of("plan_json", Map.of("root_cause", "payment_failed",
                        "suggested_actions", java.util.List.of("contact_customer"))));
        assertEquals(200, plan.getStatusCode().value(), String.valueOf(plan.getBody()));
        assertEquals("payment_failed", plan.getBody().path("data").path("plan_json")
                .path("root_cause").asText());
        assertEquals(2L, plan.getBody().path("data").path("version").asLong());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ANOMALY_PLAN_SAVED' AND biz_id = ?", store, ticket1));
        assertEquals(403, opsPost(store, cs, "/api/ops/order-anomalies/" + ticket1 + "/plan",
                Map.of("plan_json", Map.of("k", "v"))).getStatusCode().value());

        ResponseEntity<JsonNode> expedite = opsPost(store, cs,
                "/api/ops/order-anomalies/" + ticket1 + "/actions",
                TestHttpSupport.map("action_type", "EXPEDITE_WAREHOUSE", "params",
                        Map.of("order_id", order1, "reason", "催促仓库")));
        assertEquals(200, expedite.getStatusCode().value(), String.valueOf(expedite.getBody()));
        assertEquals("EXPEDITE_WAREHOUSE", expedite.getBody().path("data").path("action_type").asText());
        assertEquals("EXECUTED", expedite.getBody().path("data").path("status").asText());
        assertTrue(expedite.getBody().path("data").path("approval_id").isNull());
        String expediteNotification = expedite.getBody().path("data").path("result_json")
                .path("notification_id").asText();
        assertEquals(1, countRows("SELECT COUNT(*) FROM notifications WHERE id = ? "
                + "AND audience = 'STORE_OPS' AND notification_type = 'EXPEDITE_WAREHOUSE' "
                + "AND status = 'CREATED'", expediteNotification));

        ResponseEntity<JsonNode> contact = opsPost(store, ops,
                "/api/ops/order-anomalies/" + ticket1 + "/actions",
                TestHttpSupport.map("action_type", "CONTACT_CUSTOMER", "params",
                        Map.of("order_id", order1, "content", "请联系客服 13800138000")));
        assertEquals(200, contact.getStatusCode().value(), String.valueOf(contact.getBody()));
        assertEquals("CONTACT_CUSTOMER", contact.getBody().path("data").path("action_type").asText());
        String contactNotification = contact.getBody().path("data").path("result_json")
                .path("notification_id").asText();
        Map<String, Object> notificationRow = jdbcTemplate.queryForMap(
                "SELECT audience, user_id, notification_type, content, status "
                        + "FROM notifications WHERE id = ?", contactNotification);
        assertEquals("USER", notificationRow.get("audience"));
        assertEquals(buyer.id(), notificationRow.get("user_id"));
        assertEquals("CUSTOMER_CONTACT", notificationRow.get("notification_type"));
        String contactContent = String.valueOf(notificationRow.get("content"));
        assertFalse(contactContent.contains("13800138000"), contactContent);
        assertTrue(contactContent.contains("138****8000"), contactContent);
        assertEquals("CREATED", notificationRow.get("status"));

        ResponseEntity<JsonNode> markRisk = opsPost(store, ops,
                "/api/ops/order-anomalies/" + ticket1 + "/actions",
                TestHttpSupport.map("action_type", "MARK_ORDER_RISK", "params",
                        Map.of("order_id", order1, "risk_level", "HIGH", "reason", "支付异常")));
        assertEquals(200, markRisk.getStatusCode().value(), String.valueOf(markRisk.getBody()));
        assertEquals("HIGH", markRisk.getBody().path("data").path("result_json")
                .path("risk_level").asText());
        assertEquals("HIGH", jdbcTemplate.queryForObject(
                "SELECT risk_level FROM orders WHERE id = ?", String.class, order1));
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT version FROM orders WHERE id = ?", Long.class, order1));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ORDER_RISK_MARKED' AND biz_id = ?", store, order1));
        JsonNode afterActions = opsGet(store, cs, "/api/ops/order-anomalies/" + ticket1)
                .getBody().path("data");
        assertEquals(3, afterActions.path("actions").size());
        assertEquals(3, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'anomaly.action.executed'", store));

        ResponseEntity<JsonNode> stale = opsPost(store, ops,
                "/api/ops/order-anomalies/" + ticket1 + "/actions",
                TestHttpSupport.map("action_type", "EXPEDITE_WAREHOUSE", "params",
                        Map.of("order_id", order1, "reason", "旧版本", "expected_order_version", 0)));
        assertEquals(409, stale.getStatusCode().value(), String.valueOf(stale.getBody()));
        assertEquals("VERSION_CONFLICT", stale.getBody().path("code").asText());
        assertEquals(3, countRows("SELECT COUNT(*) FROM anomaly_actions WHERE ticket_id = ?", ticket1));

        assertEquals(400, opsPost(store, ops, "/api/ops/order-anomalies/" + ticket1
                + "/manual-takeover", Map.of("reason", "  ")).getStatusCode().value());
        ResponseEntity<JsonNode> takeover = opsPost(store, ops,
                "/api/ops/order-anomalies/" + ticket1 + "/manual-takeover",
                Map.of("reason", "转人工处理"));
        assertEquals(200, takeover.getStatusCode().value(), String.valueOf(takeover.getBody()));
        assertEquals("MANUAL", takeover.getBody().path("data").path("status").asText());
        assertEquals(3L, takeover.getBody().path("data").path("version").asLong());
        assertEquals(4, countRows("SELECT COUNT(*) FROM anomaly_actions WHERE ticket_id = ?",
                ticket1));
        assertEquals(1, countRows("SELECT COUNT(*) FROM anomaly_actions WHERE ticket_id = ? "
                + "AND action_type = 'MANUAL_TAKEOVER' AND status = 'EXECUTED'", ticket1));
        assertEquals(200, opsPost(store, ops, "/api/ops/order-anomalies/" + ticket1
                + "/manual-takeover", Map.of("reason", "重复")).getStatusCode().value());
        assertEquals(4, countRows("SELECT COUNT(*) FROM anomaly_actions WHERE ticket_id = ?",
                ticket1));

        assertEquals(400, opsPost(store, ops, "/api/ops/order-anomalies/" + ticket1 + "/close",
                Map.of("reason", " ")).getStatusCode().value());
        ResponseEntity<JsonNode> closed = opsPost(store, ops,
                "/api/ops/order-anomalies/" + ticket1 + "/close", Map.of("reason", "已完成处理"));
        assertEquals(200, closed.getStatusCode().value(), String.valueOf(closed.getBody()));
        assertEquals("CLOSED", closed.getBody().path("data").path("status").asText());
        assertEquals("已完成处理", closed.getBody().path("data").path("close_reason").asText());
        assertFalse(closed.getBody().path("data").path("closed_at").isNull());
        assertEquals(4L, closed.getBody().path("data").path("version").asLong());
        assertEquals(null, jdbcTemplate.queryForObject(
                "SELECT active_key FROM anomaly_tickets WHERE id = ?", String.class, ticket1));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ANOMALY_CLOSED' AND biz_id = ?", store, ticket1));
        assertEquals(200, opsPost(store, ops, "/api/ops/order-anomalies/" + ticket1 + "/close",
                Map.of("reason", "重复关闭")).getStatusCode().value());
        assertEquals(409, opsPost(store, ops, "/api/ops/order-anomalies/" + ticket1 + "/ack",
                null).getStatusCode().value());
        assertEquals(409, opsPost(store, ops, "/api/ops/order-anomalies/" + ticket1 + "/plan",
                Map.of("plan_json", Map.of("k", "v"))).getStatusCode().value());
        assertEquals(409, opsPost(store, cs, "/api/ops/order-anomalies/" + ticket1 + "/actions",
                TestHttpSupport.map("action_type", "EXPEDITE_WAREHOUSE", "params",
                        Map.of("order_id", order1, "reason", "关闭后"))).getStatusCode().value());

        String expediteApproval = propose(store, ops, key("expagent"), "EXPEDITE_WAREHOUSE",
                "CONFIRMATION", Map.of("order_id", order2, "anomaly_id", ticket2,
                        "reason", "催仓"), "催仓", null)
                .getBody().path("data").path("approval_id").asText();
        assertEquals(1, countRows("SELECT COUNT(*) FROM notifications WHERE store_id = ? "
                + "AND notification_type = 'EXPEDITE_WAREHOUSE'", store));
        assertEquals(0, countRows("SELECT COUNT(*) FROM anomaly_actions WHERE ticket_id = ?", ticket2));
        ResponseEntity<JsonNode> expediteConfirmed = confirm(store, approver, expediteApproval,
                key("expagentconf"), "确认");
        assertEquals(200, expediteConfirmed.getStatusCode().value(),
                String.valueOf(expediteConfirmed.getBody()));
        assertEquals("EXECUTED", expediteConfirmed.getBody().path("data").path("status").asText());
        assertEquals(2, countRows("SELECT COUNT(*) FROM notifications WHERE store_id = ? "
                + "AND notification_type = 'EXPEDITE_WAREHOUSE'", store));
        assertEquals(1, countRows("SELECT COUNT(*) FROM anomaly_actions WHERE ticket_id = ? "
                + "AND action_type = 'EXPEDITE_WAREHOUSE' AND approval_id = ?",
                ticket2, expediteApproval));
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'anomaly.action.executed' AND aggregate_id IN "
                + "(SELECT id FROM anomaly_actions WHERE ticket_id = ? AND approval_id = ?)",
                store, ticket2, expediteApproval));

        String contactApproval = propose(store, ops, key("contrej"), "CONTACT_CUSTOMER",
                "CONFIRMATION", Map.of("order_id", order2, "anomaly_id", ticket2,
                        "channel", "IN_APP", "content", "不应发送"), "联系", null)
                .getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> rejected = reject(store, approver, contactApproval,
                key("contrejdec"), "拒绝");
        assertEquals(200, rejected.getStatusCode().value(), String.valueOf(rejected.getBody()));
        assertEquals(1, countRows("SELECT COUNT(*) FROM notifications WHERE store_id = ? "
                + "AND notification_type = 'CUSTOMER_CONTACT'", store));
        assertEquals(1, countRows("SELECT COUNT(*) FROM anomaly_actions WHERE ticket_id = ?", ticket2));
        assertEquals("OPEN", jdbcTemplate.queryForObject(
                "SELECT status FROM anomaly_tickets WHERE id = ?", String.class, ticket2));

        String riskApproval = propose(store, ops, key("riskagent"), "MARK_ORDER_RISK",
                "CONFIRMATION", Map.of("order_id", order2, "risk_level", "MEDIUM",
                        "reason", "风险核查"), "标风险", null)
                .getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> riskConfirmed = confirm(store, approver, riskApproval,
                key("riskagentconf"), "确认");
        assertEquals(200, riskConfirmed.getStatusCode().value(),
                String.valueOf(riskConfirmed.getBody()));
        assertEquals("MEDIUM", jdbcTemplate.queryForObject(
                "SELECT risk_level FROM orders WHERE id = ?", String.class, order2));
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT version FROM orders WHERE id = ?", Long.class, order2));
        assertEquals(1, countRows("SELECT COUNT(*) FROM anomaly_actions WHERE ticket_id = ? "
                + "AND action_type = 'MARK_ORDER_RISK' AND approval_id = ?", ticket2, riskApproval));

        String versionApproval = propose(store, ops, key("veragent"), "EXPEDITE_WAREHOUSE",
                "CONFIRMATION", Map.of("order_id", order2, "anomaly_id", ticket2,
                        "reason", "再次催仓"), "催仓", null)
                .getBody().path("data").path("approval_id").asText();
        jdbcTemplate.update("UPDATE orders SET version = version + 1 WHERE id = ?", order2);
        ResponseEntity<JsonNode> versionConflict = confirm(store, approver, versionApproval,
                key("veragentconf"), "确认");
        assertEquals(409, versionConflict.getStatusCode().value(),
                String.valueOf(versionConflict.getBody()));
        assertEquals("VERSION_CONFLICT", versionConflict.getBody().path("code").asText());
        assertEquals(2, countRows("SELECT COUNT(*) FROM notifications WHERE store_id = ? "
                + "AND notification_type = 'EXPEDITE_WAREHOUSE'", store));
        assertEquals(2, countRows("SELECT COUNT(*) FROM anomaly_actions WHERE ticket_id = ?", ticket2));

        // Audit query filters and masking.
        ResponseEntity<JsonNode> auditClosed = opsGet(store, cs,
                "/api/ops/audit-logs?action=ANOMALY_CLOSED&biz_id=" + ticket1);
        assertEquals(200, auditClosed.getStatusCode().value(), String.valueOf(auditClosed.getBody()));
        assertEquals(1, auditClosed.getBody().path("data").path("total").asInt());
        assertEquals("ANOMALY_CLOSED", auditClosed.getBody().path("data").path("items").get(0)
                .path("action").asText());
        String sensitiveId = UuidV7.nextString();
        jdbcTemplate.update(
                "INSERT INTO audit_logs (id, store_id, actor_type, actor_id, source, biz_type, biz_id, "
                        + "action, before_json, after_json, created_at, updated_at) VALUES (?, ?, "
                        + "'SYSTEM', NULL, 'TEST', 'TEST', ?, 'SENSITIVE_TEST', "
                        + "'{\"phone\":\"13800138000\",\"address\":\"北京市海淀区测试路1号\",\"secret\":\"raw-token\"}', "
                        + "'{\"note\":\"联系13800138000\",\"email\":\"a@b.com\"}', NOW(3), NOW(3))",
                sensitiveId, store, UuidV7.nextString());
        JsonNode sensitive = opsGet(store, ops,
                "/api/ops/audit-logs?action=SENSITIVE_TEST").getBody().path("data");
        assertEquals(1, sensitive.path("total").asInt());
        JsonNode item = sensitive.path("items").get(0);
        assertEquals("138****8000", item.path("before_json").path("phone").asText());
        assertEquals("***", item.path("before_json").path("address").asText());
        assertEquals("***", item.path("before_json").path("secret").asText());
        assertFalse(item.toString().contains("13800138000"), item.toString());
        assertFalse(item.toString().contains("北京市海淀区测试路1号"), item.toString());
        assertFalse(item.toString().contains("raw-token"), item.toString());
        assertTrue(item.path("after_json").path("note").asText().contains("138****8000"));
        assertEquals("a***@b.com", item.path("after_json").path("email").asText());
        assertEquals(400, opsGet(store, ops, "/api/ops/audit-logs?biz_id=bad")
                .getStatusCode().value());
        TestUser otherAdmin = newDirectUser("oal_other", "其他管理员");
        String otherStore = newStore(otherAdmin, "Other Audit Store");
        assertEquals(0, opsGet(otherStore, otherAdmin, "/api/ops/audit-logs").getBody()
                .path("data").path("total").asInt());
        assertEquals(0, opsGet(store, ops, "/api/ops/audit-logs?action=NONE_MATCH").getBody()
                .path("data").path("total").asInt());
    }

    private String ticketColumn(String storeId, String anomalyType, String column) {
        Object value = jdbcTemplate.queryForMap(
                "SELECT " + column + " FROM anomaly_tickets WHERE store_id = ? AND anomaly_type = ?",
                storeId, anomalyType).get(column);
        return value == null ? null : String.valueOf(value);
    }

    private String ticketIdByOrder(String storeId, String orderId) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM anomaly_tickets WHERE store_id = ? AND order_id = ? "
                        + "AND anomaly_type = 'PAYMENT_EXCEPTION'", String.class, storeId, orderId);
    }

    private static String key(String prefix) {
        return prefix + "-" + UuidV7.nextString();
    }
}
