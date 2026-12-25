package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.LogisticsTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MallLogisticsIT extends LogisticsTestBase {

    @Test
    void m07ShipCreatesLogisticsAndTrace() {
        TestUser user = newUser("ship_flow");
        PaidSetup paid = createPaidOrder(user, "Ship Flow", 2500, 1, 10);
        String orderId = paid.order().orderId();
        TestUser ops = newOpsUser(paid.store(), "STORE_ADMIN", "ship_flow_ops");

        JsonNode before = ownerGet(user, "/api/mall/orders/" + orderId).getBody().path("data");
        assertFalse(before.path("has_active_refund").asBoolean());

        String shipKey = "t10-ship-flow-key";
        ResponseEntity<JsonNode> ship = shipOrder(ops, paid.store(), orderId, shipKey, null);
        assertEquals(200, ship.getStatusCode().value(), String.valueOf(ship.getBody()));
        JsonNode logistics = ship.getBody().path("data");
        String logisticsId = logistics.path("id").asText();
        String trackingNo = logistics.path("tracking_no").asText();
        assertEquals(paid.store(), logistics.path("store_id").asText());
        assertEquals(orderId, logistics.path("order_id").asText());
        assertEquals("ORIGINAL", logistics.path("shipment_type").asText());
        assertTrue(logistics.path("reshipment_id").isNull());
        assertEquals("MOCKTRACK-" + orderId, trackingNo);
        assertEquals("MOCK", logistics.path("carrier").asText());
        assertEquals("CREATED", logistics.path("status").asText());
        assertFalse(logistics.path("shipped_at").asText().isBlank());
        assertTrue(logistics.path("delivered_at").isNull());
        assertEquals(1, logistics.path("events").size());
        JsonNode initialEvent = logistics.path("events").get(0);
        assertEquals("CREATED", initialEvent.path("event_code").asText());
        assertEquals(logisticsId, initialEvent.path("logistics_id").asText());
        assertFalse(initialEvent.path("event_time").asText().isBlank());
        assertTrue(logistics.path("mock_logistics").path("available").asBoolean());
        assertEquals("mock", logistics.path("mock_logistics").path("provider").asText());
        assertEquals(5, logistics.path("mock_logistics").path("event_codes").size());
        String shipText = ship.getBody().toString();
        assertFalse(shipText.contains("external_event_id"));
        assertFalse(shipText.contains("shipment-created:"));
        assertFalse(shipText.contains(TEST_LOGISTICS_SECRET));
        assertFalse(shipText.toLowerCase().contains("signature"));

        assertEquals("SHIPPED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, orderId));
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT shipped_at FROM orders WHERE id = ?", Timestamp.class, orderId));
        assertEquals(1, count("SELECT COUNT(*) FROM logistics WHERE order_id = ?", orderId));
        Map<String, Object> logisticsRow = jdbcTemplate.queryForMap(
                "SELECT * FROM logistics WHERE id = ?", logisticsId);
        assertEquals("ORIGINAL", logisticsRow.get("shipment_type"));
        assertEquals(trackingNo, logisticsRow.get("tracking_no"));
        assertEquals(1, count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?", logisticsId));
        assertEquals("shipment-created:" + logisticsId, jdbcTemplate.queryForObject(
                "SELECT external_event_id FROM logistics_events WHERE logistics_id = ?",
                String.class, logisticsId));

        assertEquals(1, count("SELECT COUNT(*) FROM notifications WHERE store_id = ? "
                + "AND user_id = ? AND audience = 'USER' AND notification_type = 'ORDER_SHIPPED' "
                + "AND status = 'CREATED'", paid.store(), user.id()));
        Map<String, Object> notification = jdbcTemplate.queryForMap(
                "SELECT payload_json, content FROM notifications WHERE store_id = ?", paid.store());
        String notificationText = String.valueOf(notification.get("payload_json"))
                + String.valueOf(notification.get("content"));
        assertFalse(notificationText.contains("13800138000"));
        assertFalse(notificationText.contains("支付测试地址"));

        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.shipped' AND aggregate_id = ?", paid.store(), orderId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'logistics.updated' AND aggregate_id = ?", paid.store(), logisticsId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ORDER_SHIPPED' AND biz_id = ?", paid.store(), orderId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'LOGISTICS_CREATED' AND biz_id = ?", paid.store(), logisticsId));
        String auditText = String.valueOf(jdbcTemplate.queryForList(
                "SELECT before_json, after_json FROM audit_logs WHERE store_id = ?", paid.store()));
        assertFalse(auditText.contains("13800138000"));
        assertFalse(auditText.contains("支付测试地址"));

        ResponseEntity<JsonNode> replay = shipOrder(ops, paid.store(), orderId, shipKey, null);
        assertEquals(200, replay.getStatusCode().value(), String.valueOf(replay.getBody()));
        assertEquals(logisticsId, replay.getBody().path("data").path("id").asText());
        assertEquals(trackingNo, replay.getBody().path("data").path("tracking_no").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM logistics WHERE order_id = ?", orderId));
        assertEquals(1, count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?", logisticsId));
        assertEquals(1, count("SELECT COUNT(*) FROM notifications WHERE store_id = ?", paid.store()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.shipped' AND aggregate_id = ?", paid.store(), orderId));

        ResponseEntity<JsonNode> differentKey = shipOrder(ops, paid.store(), orderId,
                "t10-ship-flow-key-2", "MOCK");
        assertEquals(409, differentKey.getStatusCode().value(), String.valueOf(differentKey.getBody()));
        assertEquals("STATE_CONFLICT", differentKey.getBody().path("code").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM logistics WHERE order_id = ?", orderId));

        // OPS role ships with trimmed carrier; CS is forbidden; long carrier / missing key rejected.
        PaidSetup paid2 = createPaidOrder(user, "Ship Role", 2100, 1, 10);
        TestUser opsRole = newOpsUser(paid2.store(), "OPS", "ship_role_ops");
        ResponseEntity<JsonNode> opsShip = shipOrder(opsRole, paid2.store(),
                paid2.order().orderId(), "t10-ship-ops-key", "  SF Express  ");
        assertEquals(200, opsShip.getStatusCode().value(), String.valueOf(opsShip.getBody()));
        assertEquals("SF Express", opsShip.getBody().path("data").path("carrier").asText());

        PaidSetup paid3 = createPaidOrder(user, "Ship CS", 2200, 1, 10);
        TestUser cs = newOpsUser(paid3.store(), "CS", "ship_role_cs");
        ResponseEntity<JsonNode> csShip = shipOrder(cs, paid3.store(), paid3.order().orderId(),
                "t10-ship-cs-key", null);
        assertEquals(403, csShip.getStatusCode().value());
        assertEquals("FORBIDDEN", csShip.getBody().path("code").asText());

        TestUser owner2 = newOpsUser(paid3.store(), "STORE_ADMIN", "ship_role_admin");
        ResponseEntity<JsonNode> tooLong = shipOrder(owner2, paid3.store(),
                paid3.order().orderId(), "t10-ship-long-key", "C".repeat(65));
        assertEquals(400, tooLong.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", tooLong.getBody().path("code").asText());
        ResponseEntity<JsonNode> missingKey = shipOrder(owner2, paid3.store(),
                paid3.order().orderId(), null, null);
        assertEquals(400, missingKey.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", missingKey.getBody().path("code").asText());

        HttpHeaders noStore = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), owner2.token(),
                null, null);
        noStore.set("Idempotency-Key", "t10-ship-nostore-key");
        ResponseEntity<JsonNode> missingStore = TestHttpSupport.post(restTemplate,
                url("/api/ops/orders/" + paid3.order().orderId() + "/ship"), Map.of(), noStore);
        assertEquals(403, missingStore.getStatusCode().value());
        assertEquals("FORBIDDEN", missingStore.getBody().path("code").asText());
    }

    @Test
    void activeRefundBlocksShippingAndAuditsIndependently() {
        TestUser user = newUser("ship_refund");
        PaidSetup paid = createPaidOrder(user, "Ship Refund", 2600, 1, 10);
        String orderId = paid.order().orderId();
        TestUser ops = newOpsUser(paid.store(), "STORE_ADMIN", "ship_refund_ops");
        String refundId = insertRefund(paid.store(), orderId, user.id(), "PENDING_APPROVAL");

        JsonNode detail = ownerGet(user, "/api/mall/orders/" + orderId).getBody().path("data");
        assertTrue(detail.path("has_active_refund").asBoolean());
        assertEquals(1, detail.path("refunds").size());
        assertEquals(refundId, detail.path("refunds").get(0).path("id").asText());
        assertEquals("PENDING_APPROVAL", detail.path("refunds").get(0).path("status").asText());

        List<String> activeStatuses = List.of("PENDING_APPROVAL", "APPROVED", "REFUNDING");
        int attempt = 0;
        for (String status : activeStatuses) {
            jdbcTemplate.update("UPDATE refunds SET status = ? WHERE id = ?", status, refundId);
            attempt++;
            ResponseEntity<JsonNode> response = shipOrder(ops, paid.store(), orderId,
                    "t10-refund-ship-key-" + attempt, null);
            assertEquals(409, response.getStatusCode().value(), String.valueOf(response.getBody()));
            assertEquals("REFUND_IN_PROGRESS", response.getBody().path("code").asText());
            assertEquals("PAID", jdbcTemplate.queryForObject(
                    "SELECT status FROM orders WHERE id = ?", String.class, orderId));
            assertEquals(0, count("SELECT COUNT(*) FROM logistics WHERE order_id = ?", orderId));
        }
        assertEquals(3, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ORDER_SHIP_REFUSED' AND biz_id = ?", paid.store(), orderId));

        jdbcTemplate.update("UPDATE refunds SET status = 'SUCCEEDED' WHERE id = ?", refundId);
        JsonNode afterRefund = ownerGet(user, "/api/mall/orders/" + orderId).getBody().path("data");
        assertFalse(afterRefund.path("has_active_refund").asBoolean());
        ResponseEntity<JsonNode> shipped = shipOrder(ops, paid.store(), orderId,
                "t10-refund-ship-key-final", null);
        assertEquals(200, shipped.getStatusCode().value(), String.valueOf(shipped.getBody()));
        JsonNode shippedDetail = ownerGet(user, "/api/mall/orders/" + orderId).getBody().path("data");
        assertEquals("SHIPPED", shippedDetail.path("status").asText());
        assertFalse(shippedDetail.path("has_active_refund").asBoolean());
    }

    @Test
    void m07LogisticsDrivesOrderShippedDelivered() {
        TestUser user = newUser("log_life");
        TestUser other = newUser("log_life_other");
        ShippedSetup shipped = createShippedOrder(user, "Log Lifecycle", 2700, 1, 10);
        String orderId = shipped.order().orderId();
        String logisticsId = shipped.logisticsId();
        String trackingNo = shipped.trackingNo();
        TestUser cs = newOpsUser(shipped.store(), "CS", "log_life_cs");
        String foreignStore = newStore("Log Life Foreign Store");
        TestUser foreignOps = newOpsUser(foreignStore, "STORE_ADMIN", "log_life_foreign");

        Instant t0 = Instant.now().plusSeconds(30).truncatedTo(ChronoUnit.MILLIS);

        // Owner / ops query authorization matrix.
        ResponseEntity<JsonNode> ownerLogistics = ownerGet(user,
                "/api/mall/orders/" + orderId + "/logistics");
        assertEquals(200, ownerLogistics.getStatusCode().value(), String.valueOf(ownerLogistics.getBody()));
        JsonNode ownerData = ownerLogistics.getBody().path("data");
        assertEquals(1, ownerData.path("events").size());
        assertEquals("CREATED", ownerData.path("events").get(0).path("event_code").asText());
        assertFalse(ownerLogistics.getBody().toString().contains("external_event_id"));
        assertEquals(404, ownerGet(other, "/api/mall/orders/" + orderId + "/logistics")
                .getStatusCode().value());
        ResponseEntity<JsonNode> csLogistics = opsGet(cs, shipped.store(),
                "/api/ops/orders/" + orderId + "/logistics");
        assertEquals(200, csLogistics.getStatusCode().value(), String.valueOf(csLogistics.getBody()));
        assertEquals(logisticsId, csLogistics.getBody().path("data").path("id").asText());
        ResponseEntity<JsonNode> foreignLogistics = opsGet(foreignOps, foreignStore,
                "/api/ops/orders/" + orderId + "/logistics");
        assertEquals(403, foreignLogistics.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", foreignLogistics.getBody().path("code").asText());
        assertTrue(count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'CROSS_STORE_ACCESS_DENIED'", shipped.store()) >= 1);

        // PICKED_UP with PII description is sanitized before storage.
        String cb1 = "t10-cb-picked-" + UuidV7.nextString();
        ResponseEntity<JsonNode> picked = sendLogisticsCallback(logisticsCallback(cb1,
                "logistics.picked_up", trackingNo, t0,
                "派送到 13800138000 / test@example.com"));
        assertEquals(200, picked.getStatusCode().value(), String.valueOf(picked.getBody()));
        JsonNode ack1 = picked.getBody().path("data");
        assertTrue(ack1.path("received").asBoolean());
        assertFalse(ack1.path("duplicate").asBoolean());
        assertEquals("PROCESSED", ack1.path("outcome").asText());
        assertEquals(cb1, ack1.path("callback_id").asText());
        assertEquals(logisticsId, ack1.path("logistics_id").asText());
        assertEquals(orderId, ack1.path("order_id").asText());
        assertEquals(trackingNo, ack1.path("tracking_no").asText());
        assertEquals("PICKED_UP", ack1.path("logistics_status").asText());
        assertEquals("SHIPPED", ack1.path("order_status").asText());
        assertEquals(t0, Instant.parse(ack1.path("event_time").asText()));
        assertTrue(ack1.path("reason").isNull());
        String storedDescription = jdbcTemplate.queryForObject(
                "SELECT description FROM logistics_events WHERE external_event_id = ?",
                String.class, cb1);
        assertFalse(storedDescription.contains("13800138000"));
        assertFalse(storedDescription.contains("test@example.com"));
        assertTrue(storedDescription.contains("138****8000"));
        assertTrue(storedDescription.contains("t***@example.com"));

        JsonNode logisticsAfterPick = ownerGet(user,
                "/api/mall/orders/" + orderId + "/logistics").getBody().path("data");
        assertEquals("PICKED_UP", logisticsAfterPick.path("status").asText());
        assertEquals(2, logisticsAfterPick.path("events").size());
        assertEquals("CREATED", logisticsAfterPick.path("events").get(0).path("event_code").asText());
        assertEquals("PICKED_UP", logisticsAfterPick.path("events").get(1).path("event_code").asText());
        assertFalse(logisticsAfterPick.path("events").get(1).has("external_event_id"));

        // Forward progression, exception and recovery.
        ResponseEntity<JsonNode> transit = sendLogisticsCallback(logisticsCallback(
                "t10-cb-transit-" + UuidV7.nextString(), "logistics.in_transit", trackingNo,
                t0.plusSeconds(60), null));
        assertEquals("PROCESSED", transit.getBody().path("data").path("outcome").asText());
        assertEquals("IN_TRANSIT", transit.getBody().path("data").path("logistics_status").asText());

        ResponseEntity<JsonNode> outForDelivery = sendLogisticsCallback(logisticsCallback(
                "t10-cb-ofd-" + UuidV7.nextString(), "logistics.out_for_delivery", trackingNo,
                t0.plusSeconds(120), null));
        assertEquals("PROCESSED", outForDelivery.getBody().path("data").path("outcome").asText());
        assertEquals("OUT_FOR_DELIVERY",
                outForDelivery.getBody().path("data").path("logistics_status").asText());

        ResponseEntity<JsonNode> exception = sendLogisticsCallback(logisticsCallback(
                "t10-cb-ex-" + UuidV7.nextString(), "logistics.exception", trackingNo,
                t0.plusSeconds(180), "地址异常"));
        assertEquals("PROCESSED", exception.getBody().path("data").path("outcome").asText());
        assertEquals("EXCEPTION", exception.getBody().path("data").path("logistics_status").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ?",
                shipped.store()));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'LOGISTICS_EXCEPTION' AND biz_id = ?", shipped.store(), logisticsId));

        ResponseEntity<JsonNode> exceptionAgain = sendLogisticsCallback(logisticsCallback(
                "t10-cb-ex2-" + UuidV7.nextString(), "logistics.exception", trackingNo,
                t0.plusSeconds(240), "异常持续"));
        assertEquals("PROCESSED", exceptionAgain.getBody().path("data").path("outcome").asText());
        assertEquals("EXCEPTION",
                exceptionAgain.getBody().path("data").path("logistics_status").asText());

        ResponseEntity<JsonNode> recovered = sendLogisticsCallback(logisticsCallback(
                "t10-cb-recover-" + UuidV7.nextString(), "logistics.in_transit", trackingNo,
                t0.plusSeconds(300), "异常恢复"));
        assertEquals("PROCESSED", recovered.getBody().path("data").path("outcome").asText());
        assertEquals("IN_TRANSIT", recovered.getBody().path("data").path("logistics_status").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'LOGISTICS_EXCEPTION_RECOVERED' AND biz_id = ?",
                shipped.store(), logisticsId));

        // DELIVERED drives logistics + SHIPPED order to DELIVERED with delivered_at=event_time.
        Instant deliveredAt = t0.plusSeconds(360);
        String deliveredCallbackId = "t10-cb-delivered-" + UuidV7.nextString();
        ResponseEntity<JsonNode> delivered = sendLogisticsCallback(logisticsCallback(
                deliveredCallbackId, "logistics.delivered", trackingNo, deliveredAt, "已签收"));
        assertEquals(200, delivered.getStatusCode().value(), String.valueOf(delivered.getBody()));
        JsonNode deliveredAck = delivered.getBody().path("data");
        assertEquals("PROCESSED", deliveredAck.path("outcome").asText());
        assertEquals("DELIVERED", deliveredAck.path("logistics_status").asText());
        assertEquals("DELIVERED", deliveredAck.path("order_status").asText());
        assertEquals(deliveredAt, Instant.parse(deliveredAck.path("event_time").asText()));
        Map<String, Object> orderRow = jdbcTemplate.queryForMap(
                "SELECT status, delivered_at FROM orders WHERE id = ?", orderId);
        assertEquals("DELIVERED", orderRow.get("status"));
        assertTrue(orderRow.get("delivered_at") != null);
        Map<String, Object> logisticsRow = jdbcTemplate.queryForMap(
                "SELECT status, delivered_at FROM logistics WHERE id = ?", logisticsId);
        assertEquals("DELIVERED", logisticsRow.get("status"));
        assertTrue(logisticsRow.get("delivered_at") != null);
        JsonNode deliveredOrderView = ownerGet(user, "/api/mall/orders/" + orderId)
                .getBody().path("data");
        assertEquals("DELIVERED", deliveredOrderView.path("status").asText());
        assertEquals(LocalDateTime.ofInstant(deliveredAt, ZoneOffset.UTC),
                LocalDateTime.parse(deliveredOrderView.path("delivered_at").asText()));
        String deliveredAtText = deliveredOrderView.path("delivered_at").asText();
        JsonNode deliveredLogisticsView = ownerGet(user,
                "/api/mall/orders/" + orderId + "/logistics").getBody().path("data");
        assertEquals("DELIVERED", deliveredLogisticsView.path("status").asText());
        assertEquals(deliveredAt, Instant.parse(deliveredLogisticsView.path("delivered_at").asText()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.delivered' AND aggregate_id = ?", shipped.store(), orderId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'ORDER_DELIVERED' AND biz_id = ?", shipped.store(), orderId));
        int eventsBeforeDuplicate = count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?",
                logisticsId);
        int updatedOutboxBefore = count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'logistics.updated' AND aggregate_id = ?", shipped.store(), logisticsId);

        // Duplicate callback id -> DUPLICATE, no writes.
        ResponseEntity<JsonNode> duplicate = sendLogisticsCallback(logisticsCallback(
                deliveredCallbackId, "logistics.delivered", trackingNo, deliveredAt, "已签收"));
        assertEquals(200, duplicate.getStatusCode().value());
        assertTrue(duplicate.getBody().path("data").path("duplicate").asBoolean());
        assertEquals("DUPLICATE", duplicate.getBody().path("data").path("outcome").asText());
        assertEquals("DELIVERED", duplicate.getBody().path("data").path("logistics_status").asText());
        assertEquals(eventsBeforeDuplicate,
                count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?", logisticsId));
        assertEquals(updatedOutboxBefore, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'logistics.updated' AND aggregate_id = ?",
                shipped.store(), logisticsId));

        // Event after DELIVERED is recorded but status stays DELIVERED and is ignored.
        ResponseEntity<JsonNode> ignored = sendLogisticsCallback(logisticsCallback(
                "t10-cb-ignored-" + UuidV7.nextString(), "logistics.in_transit", trackingNo,
                deliveredAt.plusSeconds(300), "迟到的运输事件"));
        assertEquals(200, ignored.getStatusCode().value());
        assertEquals("IGNORED", ignored.getBody().path("data").path("outcome").asText());
        assertEquals("DELIVERED", ignored.getBody().path("data").path("logistics_status").asText());
        assertEquals("DELIVERED", ignored.getBody().path("data").path("order_status").asText());
        assertEquals(eventsBeforeDuplicate + 1,
                count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?", logisticsId));
        assertEquals("DELIVERED", jdbcTemplate.queryForObject(
                "SELECT status FROM logistics WHERE id = ?", String.class, logisticsId));
        assertEquals(deliveredAtText, ownerGet(user, "/api/mall/orders/" + orderId)
                .getBody().path("data").path("delivered_at").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'LOGISTICS_EVENT_IGNORED' AND biz_id = ?",
                shipped.store(), logisticsId));
        assertEquals(updatedOutboxBefore, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'logistics.updated' AND aggregate_id = ?",
                shipped.store(), logisticsId));

        JsonNode finalLogistics = opsGet(cs, shipped.store(),
                "/api/ops/orders/" + orderId + "/logistics").getBody().path("data");
        assertEquals("DELIVERED", finalLogistics.path("status").asText());
        JsonNode events = finalLogistics.path("events");
        assertEquals(eventsBeforeDuplicate + 1, events.size());
        Instant previous = Instant.EPOCH;
        for (JsonNode event : events) {
            Instant current = Instant.parse(event.path("event_time").asText());
            assertFalse(current.isBefore(previous), "events must be ordered by event_time ASC");
            previous = current;
            assertFalse(event.has("external_event_id"));
        }
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'order.delivered' AND aggregate_id = ?", shipped.store(), orderId));
    }

    @Test
    void m07StallExceptionQueryable() {
        TestUser user = newUser("log_stall");
        ShippedSetup medium = createShippedOrder(user, "Stall Medium", 1800, 1, 10);
        ShippedSetup high = createShippedOrder(user, "Stall High", 1900, 1, 10);
        ShippedSetup low = createShippedOrder(user, "Stall Low", 2000, 1, 10);
        setAnomalyConfig(medium.store(), 2, 48, 24);
        setAnomalyConfig(high.store(), 2, 48, 24);
        setAnomalyConfig(low.store(), 2, 48, 24);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        setLogisticsEventTime(medium.logisticsId(), "CREATED", now.minusHours(30));
        setLogisticsEventTime(high.logisticsId(), "CREATED", now.minusHours(50));
        setLogisticsEventTime(low.logisticsId(), "CREATED", now.minusHours(10));

        int detected = logisticsStallService.scanStalledLogistics(now);
        assertTrue(detected >= 3, "expected at least 3 stalled logistics, got " + detected);

        assertStalledTicket(medium, "MEDIUM", "P2");
        assertStalledTicket(high, "HIGH", "P1");
        assertStalledTicket(low, "LOW", "P3");

        for (ShippedSetup setup : List.of(medium, high, low)) {
            assertEquals("STALLED", jdbcTemplate.queryForObject(
                    "SELECT status FROM logistics WHERE id = ?", String.class, setup.logisticsId()));
            assertEquals("SHIPPED", jdbcTemplate.queryForObject(
                    "SELECT status FROM orders WHERE id = ?", String.class, setup.order().orderId()));
            assertEquals(1, count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ? "
                    + "AND event_code = 'STALLED'", setup.logisticsId()));
            assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                    + "AND event_type = 'logistics.updated' AND aggregate_id = ? "
                    + "AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.status')) = 'STALLED'",
                    setup.store(), setup.logisticsId()));
            assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                    + "AND event_type = 'anomaly.detected'", setup.store()));
            Map<String, Object> ticket = jdbcTemplate.queryForMap(
                    "SELECT * FROM anomaly_tickets WHERE store_id = ? AND order_id = ?",
                    setup.store(), setup.order().orderId());
            assertEquals("LOGISTICS_STALLED", ticket.get("anomaly_type"));
            assertEquals("ORDER", ticket.get("scope_type"));
            assertEquals(setup.order().orderId(), ticket.get("scope_id"));
            assertEquals("OPEN", ticket.get("status"));
            assertEquals(0L, ((Number) ticket.get("version")).longValue());
            assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                    + "AND action = 'LOGISTICS_STALLED' AND biz_id = ?",
                    setup.store(), setup.order().orderId()));
            try {
                JsonNode evidence = objectMapper.readTree(String.valueOf(ticket.get("evidence_json")));
                assertEquals(setup.logisticsId(), evidence.path("logistics_id").asText());
                assertEquals(setup.trackingNo(), evidence.path("tracking_no").asText());
                assertEquals(setup.order().orderId(), evidence.path("order_id").asText());
                assertEquals("STALLED", evidence.path("status").asText());
                assertTrue(evidence.has("last_event_time"));
                assertEquals("CREATED", evidence.path("last_event_code").asText());
                assertEquals(2, evidence.path("stall_hours").asInt());
                assertTrue(evidence.has("duration"));
            } catch (Exception ex) {
                throw new AssertionError(ex);
            }
        }

        // Second scan is idempotent: STALLED rows are no longer candidates.
        logisticsStallService.scanStalledLogistics(now.plusMinutes(1));
        for (ShippedSetup setup : List.of(medium, high, low)) {
            assertEquals(1, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? "
                    + "AND order_id = ?", setup.store(), setup.order().orderId()));
            assertEquals(1, count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ? "
                    + "AND event_code = 'STALLED'", setup.logisticsId()));
            assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                    + "AND action = 'LOGISTICS_STALLED' AND biz_id = ?",
                    setup.store(), setup.order().orderId()));
        }

        // IN_TRANSIT recovers logistics; anomaly ticket is not auto-closed (T14 owns workflow).
        Instant recoverTime = now.plusHours(1).atOffset(ZoneOffset.UTC).toInstant();
        ResponseEntity<JsonNode> recover = sendLogisticsCallback(logisticsCallback(
                "t10-cb-stall-recover-" + UuidV7.nextString(), "logistics.in_transit",
                medium.trackingNo(), recoverTime, null));
        assertEquals(200, recover.getStatusCode().value(), String.valueOf(recover.getBody()));
        assertEquals("PROCESSED", recover.getBody().path("data").path("outcome").asText());
        assertEquals("IN_TRANSIT", recover.getBody().path("data").path("logistics_status").asText());
        assertEquals("IN_TRANSIT", jdbcTemplate.queryForObject(
                "SELECT status FROM logistics WHERE id = ?", String.class, medium.logisticsId()));
        Map<String, Object> ticketAfter = jdbcTemplate.queryForMap(
                "SELECT status, closed_at, close_reason FROM anomaly_tickets WHERE store_id = ? "
                        + "AND order_id = ?", medium.store(), medium.order().orderId());
        assertEquals("OPEN", ticketAfter.get("status"));
        assertTrue(ticketAfter.get("closed_at") == null);
        assertEquals(2, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'LOGISTICS_UPDATED' AND biz_id = ?",
                medium.store(), medium.logisticsId()));

        // EXCEPTION is queryable by ops/agent-facing read surfaces and adds audit only (no anomaly type).
        Instant exceptionTime = recoverTime.plusSeconds(60);
        ResponseEntity<JsonNode> exception = sendLogisticsCallback(logisticsCallback(
                "t10-cb-stall-ex-" + UuidV7.nextString(), "logistics.exception",
                medium.trackingNo(), exceptionTime, "派送异常"));
        assertEquals(200, exception.getStatusCode().value(), String.valueOf(exception.getBody()));
        assertEquals("PROCESSED", exception.getBody().path("data").path("outcome").asText());
        assertEquals("EXCEPTION", exception.getBody().path("data").path("logistics_status").asText());
        TestUser cs = newOpsUser(medium.store(), "CS", "stall_query_cs");
        JsonNode queried = opsGet(cs, medium.store(),
                "/api/ops/orders/" + medium.order().orderId() + "/logistics")
                .getBody().path("data");
        assertEquals("EXCEPTION", queried.path("status").asText());
        assertEquals("EXCEPTION", queried.path("events").get(queried.path("events").size() - 1)
                .path("event_code").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'LOGISTICS_EXCEPTION' AND biz_id = ?",
                medium.store(), medium.logisticsId()));
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? "
                + "AND anomaly_type = 'LOGISTICS_STALLED'", medium.store()));
    }

    private void assertStalledTicket(ShippedSetup setup, String risk, String priority) {
        Map<String, Object> ticket = jdbcTemplate.queryForMap(
                "SELECT * FROM anomaly_tickets WHERE store_id = ? AND order_id = ?",
                setup.store(), setup.order().orderId());
        assertEquals("LOGISTICS_STALLED", ticket.get("anomaly_type"));
        assertEquals("LOGISTICS_STALLED:ORDER:" + setup.order().orderId(), ticket.get("active_key"));
        assertEquals(risk, ticket.get("risk_level"));
        assertEquals(priority, ticket.get("priority"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'LOGISTICS_STALLED' AND biz_id = ?",
                setup.store(), setup.order().orderId()));
    }
}
