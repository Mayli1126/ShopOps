package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.LogisticsTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogisticsCallbackSecurityIT extends LogisticsTestBase {

    @Test
    void signatureTimestampValidationUnknownInputsCrossIdOutOfOrderAndDuplicate() throws Exception {
        TestUser userA = newUser("lcb_sec_a");
        TestUser userB = newUser("lcb_sec_b");
        ShippedSetup a = createShippedOrder(userA, "Log Cb Sec A", 2000, 1, 10);
        ShippedSetup b = createShippedOrder(userB, "Log Cb Sec B", 2100, 1, 10);
        Instant base = Instant.now().plusSeconds(30).truncatedTo(ChronoUnit.MILLIS);
        String ts = String.valueOf(Instant.now().getEpochSecond());
        String callbackId = "t10-sec-" + UuidV7.nextString();
        Map<String, Object> envelope = logisticsEnvelope(callbackId, "logistics.picked_up",
                a.trackingNo(), base, null);
        String raw = objectMapper.writeValueAsString(envelope);
        String validSig = signLogistics(ts, callbackId, raw);

        // Bad signature / tampered raw body / missing headers / bad timestamp -> 401.
        ResponseEntity<JsonNode> badSig = sendLogisticsCallbackRaw("mock", callbackId, ts,
                raw.getBytes(StandardCharsets.UTF_8), "deadbeef");
        assertEquals(401, badSig.getStatusCode().value(), String.valueOf(badSig.getBody()));
        assertEquals("WEBHOOK_SIGNATURE_INVALID", badSig.getBody().path("code").asText());

        String tamperedRaw = raw.replace(a.trackingNo(), b.trackingNo());
        ResponseEntity<JsonNode> tampered = sendLogisticsCallbackRaw("mock", callbackId, ts,
                tamperedRaw.getBytes(StandardCharsets.UTF_8), validSig);
        assertEquals(401, tampered.getStatusCode().value());
        assertEquals("WEBHOOK_SIGNATURE_INVALID", tampered.getBody().path("code").asText());

        assertEquals(401, sendLogisticsCallbackRaw("mock", null, ts,
                raw.getBytes(StandardCharsets.UTF_8), validSig).getStatusCode().value());
        assertEquals(401, sendLogisticsCallbackRaw("mock", callbackId, null,
                raw.getBytes(StandardCharsets.UTF_8), validSig).getStatusCode().value());
        assertEquals(401, sendLogisticsCallbackRaw("mock", callbackId, ts,
                raw.getBytes(StandardCharsets.UTF_8), null).getStatusCode().value());

        String badTs = "not-a-timestamp";
        ResponseEntity<JsonNode> badTsResponse = sendLogisticsCallbackRaw("mock", callbackId, badTs,
                raw.getBytes(StandardCharsets.UTF_8), signLogistics(badTs, callbackId, raw));
        assertEquals(401, badTsResponse.getStatusCode().value());
        assertEquals("WEBHOOK_SIGNATURE_INVALID", badTsResponse.getBody().path("code").asText());

        String expiredTs = String.valueOf(Instant.now().minusSeconds(10 * 60).getEpochSecond());
        ResponseEntity<JsonNode> expired = sendLogisticsCallbackRaw("mock", callbackId, expiredTs,
                raw.getBytes(StandardCharsets.UTF_8), signLogistics(expiredTs, callbackId, raw));
        assertEquals(401, expired.getStatusCode().value(), String.valueOf(expired.getBody()));
        assertEquals("WEBHOOK_SIGNATURE_INVALID", expired.getBody().path("code").asText());
        String futureTs = String.valueOf(Instant.now().plusSeconds(10 * 60).getEpochSecond());
        assertEquals(401, sendLogisticsCallbackRaw("mock", callbackId, futureTs,
                raw.getBytes(StandardCharsets.UTF_8), signLogistics(futureTs, callbackId, raw))
                .getStatusCode().value());

        // Nothing changed after rejected callbacks.
        assertEquals("CREATED", jdbcTemplate.queryForObject(
                "SELECT status FROM logistics WHERE id = ?", String.class, a.logisticsId()));
        assertEquals(1, count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?",
                a.logisticsId()));
        assertEquals(1, count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?",
                b.logisticsId()));

        // Unknown provider -> 400.
        ResponseEntity<JsonNode> unknownProvider = sendLogisticsCallbackRaw("alipay", callbackId,
                ts, raw.getBytes(StandardCharsets.UTF_8), validSig);
        assertEquals(400, unknownProvider.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", unknownProvider.getBody().path("code").asText());

        // Malformed JSON / empty envelope / unknown event / provider mismatch / bad payload -> 400.
        String malformed = "{broken";
        assertEquals(400, sendLogisticsCallbackRaw("mock", callbackId, ts,
                malformed.getBytes(StandardCharsets.UTF_8), signLogistics(ts, callbackId, malformed))
                .getStatusCode().value());
        String empty = "{}";
        assertEquals(400, sendLogisticsCallbackRaw("mock", callbackId, ts,
                empty.getBytes(StandardCharsets.UTF_8), signLogistics(ts, callbackId, empty))
                .getStatusCode().value());
        Map<String, Object> unknownEvent = logisticsEnvelope("t10-unk-event-" + UuidV7.nextString(),
                "logistics.created", a.trackingNo(), base, null);
        ResponseEntity<JsonNode> unknownEventResp = sendLogisticsCallback(
                signLogisticsEnvelope(unknownEvent.get("event_id").toString(), ts, unknownEvent));
        assertEquals(400, unknownEventResp.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", unknownEventResp.getBody().path("code").asText());

        Map<String, Object> mismatch = logisticsEnvelope("t10-mismatch-" + UuidV7.nextString(),
                "logistics.picked_up", a.trackingNo(), base, null);
        mismatch.put("provider", "other");
        assertEquals(400, sendLogisticsCallback(
                signLogisticsEnvelope(mismatch.get("event_id").toString(), ts, mismatch))
                .getStatusCode().value());

        Map<String, Object> unknownTracking = logisticsEnvelope("t10-unk-track-" + UuidV7.nextString(),
                "logistics.picked_up", "MOCKTRACK-UNKNOWN-" + UuidV7.nextString(), base, null);
        ResponseEntity<JsonNode> unknownTrackResp = sendLogisticsCallback(
                signLogisticsEnvelope(unknownTracking.get("event_id").toString(), ts, unknownTracking));
        assertEquals(400, unknownTrackResp.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", unknownTrackResp.getBody().path("code").asText());

        Map<String, Object> longDescription = logisticsEnvelope("t10-long-desc-" + UuidV7.nextString(),
                "logistics.picked_up", a.trackingNo(), base, "x".repeat(513));
        assertEquals(400, sendLogisticsCallback(
                signLogisticsEnvelope(longDescription.get("event_id").toString(), ts, longDescription))
                .getStatusCode().value());

        // ISO-8601 timestamp is accepted too.
        String isoCallbackId = "t10-iso-" + UuidV7.nextString();
        String isoType = Instant.now().toString();
        Map<String, Object> isoEnvelope = logisticsEnvelope(isoCallbackId, "logistics.picked_up",
                a.trackingNo(), base, null);
        String isoRaw = objectMapper.writeValueAsString(isoEnvelope);
        ResponseEntity<JsonNode> isoResponse = sendLogisticsCallbackRaw("mock", isoCallbackId,
                isoType, isoRaw.getBytes(StandardCharsets.UTF_8),
                signLogistics(isoType, isoCallbackId, isoRaw));
        assertEquals(200, isoResponse.getStatusCode().value(), String.valueOf(isoResponse.getBody()));
        assertEquals("PROCESSED", isoResponse.getBody().path("data").path("outcome").asText());

        // Cross-logistics callback id reuse is 400 and does not touch the other logistics.
        String sharedId = "t10-shared-" + UuidV7.nextString();
        ResponseEntity<JsonNode> sharedA = sendLogisticsCallback(logisticsCallback(sharedId,
                "logistics.picked_up", a.trackingNo(), base.plusSeconds(10), null));
        assertEquals(200, sharedA.getStatusCode().value(), String.valueOf(sharedA.getBody()));
        assertEquals("PROCESSED", sharedA.getBody().path("data").path("outcome").asText());
        int aEventsAfterShared = count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?",
                a.logisticsId());
        ResponseEntity<JsonNode> crossB = sendLogisticsCallback(logisticsCallback(sharedId,
                "logistics.picked_up", b.trackingNo(), base.plusSeconds(10), null));
        assertEquals(400, crossB.getStatusCode().value(), String.valueOf(crossB.getBody()));
        assertEquals("VALIDATION_ERROR", crossB.getBody().path("code").asText());
        assertEquals("CREATED", jdbcTemplate.queryForObject(
                "SELECT status FROM logistics WHERE id = ?", String.class, b.logisticsId()));
        assertEquals(1, count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?",
                b.logisticsId()));
        assertEquals(aEventsAfterShared,
                count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?", a.logisticsId()));

        // Duplicate callback id same logistics -> DUPLICATE, no writes.
        ResponseEntity<JsonNode> duplicate = sendLogisticsCallback(logisticsCallback(sharedId,
                "logistics.picked_up", a.trackingNo(), base.plusSeconds(10), null));
        assertEquals(200, duplicate.getStatusCode().value());
        assertTrue(duplicate.getBody().path("data").path("duplicate").asBoolean());
        assertEquals("DUPLICATE", duplicate.getBody().path("data").path("outcome").asText());
        assertEquals(aEventsAfterShared,
                count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?", a.logisticsId()));

        // Out-of-order event: recorded + audited, status/order unchanged, no Outbox.
        int outboxBefore = count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ?",
                a.store());
        ResponseEntity<JsonNode> outOfOrder = sendLogisticsCallback(logisticsCallback(
                "t10-ooo-" + UuidV7.nextString(), "logistics.in_transit", a.trackingNo(),
                base.plusSeconds(5), "早于最新事件"));
        assertEquals(200, outOfOrder.getStatusCode().value(), String.valueOf(outOfOrder.getBody()));
        JsonNode oooAck = outOfOrder.getBody().path("data");
        assertEquals("OUT_OF_ORDER", oooAck.path("outcome").asText());
        assertFalse(oooAck.path("duplicate").asBoolean());
        assertEquals("PICKED_UP", oooAck.path("logistics_status").asText());
        assertEquals("SHIPPED", oooAck.path("order_status").asText());
        assertEquals("PICKED_UP", jdbcTemplate.queryForObject(
                "SELECT status FROM logistics WHERE id = ?", String.class, a.logisticsId()));
        assertEquals("SHIPPED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, a.order().orderId()));
        assertEquals(aEventsAfterShared + 1,
                count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?", a.logisticsId()));
        assertEquals(outboxBefore, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ?",
                a.store()));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'LOGISTICS_EVENT_OUT_OF_ORDER' AND biz_id = ?",
                a.store(), a.logisticsId()));

        // event_time == latest progresses (>= latest is not out-of-order).
        ResponseEntity<JsonNode> equalTime = sendLogisticsCallback(logisticsCallback(
                "t10-equal-" + UuidV7.nextString(), "logistics.in_transit", a.trackingNo(),
                base.plusSeconds(10), null));
        assertEquals(200, equalTime.getStatusCode().value(), String.valueOf(equalTime.getBody()));
        assertEquals("PROCESSED", equalTime.getBody().path("data").path("outcome").asText());
        assertEquals("IN_TRANSIT", equalTime.getBody().path("data").path("logistics_status").asText());
        assertEquals(outboxBefore + 1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ?",
                a.store()));

        // Unauthenticated callback does not require JWT; other unauthenticated routes remain protected.
        assertEquals(401, TestHttpSupport.get(restTemplate, url("/api/mall/orders/" + a.order().orderId()
                        + "/logistics"), TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null,
                        null)).getStatusCode().value());
    }

    @Test
    void mockTriggerGatePermissionsAndSignedPipeline() {
        TestUser user = newUser("mock_log");
        ShippedSetup shipped = createShippedOrder(user, "Mock Log", 2200, 1, 10);
        String store = shipped.store();
        String orderId = shipped.order().orderId();
        TestUser ops = shipped.ops();
        TestUser opsRole = newOpsUser(store, "OPS", "mock_log_ops");
        TestUser cs = newOpsUser(store, "CS", "mock_log_cs");
        TestUser approver = newOpsUser(store, "APPROVER", "mock_log_approver");
        TestUser nonMember = newUser("mock_log_outsider");
        String foreignStore = newStore("Mock Log Foreign");
        TestUser foreignOps = newOpsUser(foreignStore, "STORE_ADMIN", "mock_log_foreign");

        ResponseEntity<JsonNode> opsLog = opsGet(ops, store,
                "/api/ops/orders/" + orderId + "/logistics");
        assertEquals(200, opsLog.getStatusCode().value(), String.valueOf(opsLog.getBody()));
        JsonNode mockInfo = opsLog.getBody().path("data").path("mock_logistics");
        assertTrue(mockInfo.path("available").asBoolean());
        assertEquals("mock", mockInfo.path("provider").asText());
        assertEquals(5, mockInfo.path("event_codes").size());
        JsonNode ownerLog = ownerGet(user, "/api/mall/orders/" + orderId + "/logistics")
                .getBody().path("data");
        assertTrue(ownerLog.path("mock_logistics").path("available").asBoolean());

        // Dev/test signed pipeline writes through the real callback processor.
        String triggerKey = "t10-mock-pick-key";
        String description = "模拟事件 13900139000 mock@example.com";
        ResponseEntity<JsonNode> triggered = triggerMockLogisticsEvent(ops, store, orderId,
                triggerKey, "PICKED_UP", description);
        assertEquals(200, triggered.getStatusCode().value(), String.valueOf(triggered.getBody()));
        JsonNode data = triggered.getBody().path("data");
        String callbackId = data.path("callback_id").asText();
        assertFalse(callbackId.isBlank());
        assertEquals(orderId, data.path("order_id").asText());
        assertEquals(shipped.logisticsId(), data.path("logistics_id").asText());
        assertEquals(shipped.trackingNo(), data.path("tracking_no").asText());
        assertEquals("PICKED_UP", data.path("event_code").asText());
        assertEquals("PROCESSED", data.path("outcome").asText());
        assertEquals("PICKED_UP", data.path("logistics_status").asText());
        assertEquals("SHIPPED", data.path("order_status").asText());
        assertFalse(data.path("event_time").isNull());
        assertTrue(data.path("reason").isNull());
        String responseText = triggered.getBody().toString();
        assertFalse(responseText.contains(TEST_LOGISTICS_SECRET));
        assertFalse(responseText.toLowerCase().contains("signature"));
        assertFalse(responseText.contains("raw_body"));
        String storedDesc = jdbcTemplate.queryForObject(
                "SELECT description FROM logistics_events WHERE external_event_id = ?",
                String.class, callbackId);
        assertFalse(storedDesc.contains("13900139000"));
        assertFalse(storedDesc.contains("mock@example.com"));
        assertTrue(storedDesc.contains("139****9000"));
        assertEquals("PICKED_UP", jdbcTemplate.queryForObject(
                "SELECT status FROM logistics WHERE id = ?", String.class, shipped.logisticsId()));
        assertEquals(2, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'logistics.updated' AND aggregate_id = ?",
                store, shipped.logisticsId()));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'LOGISTICS_UPDATED' AND biz_id = ?", store, shipped.logisticsId()));

        ResponseEntity<JsonNode> replay = triggerMockLogisticsEvent(ops, store, orderId,
                triggerKey, "PICKED_UP", description);
        assertEquals(200, replay.getStatusCode().value(), String.valueOf(replay.getBody()));
        assertEquals(callbackId, replay.getBody().path("data").path("callback_id").asText());
        assertEquals(2, count("SELECT COUNT(*) FROM logistics_events WHERE logistics_id = ?",
                shipped.logisticsId()));

        ResponseEntity<JsonNode> conflict = triggerMockLogisticsEvent(ops, store, orderId,
                triggerKey, "IN_TRANSIT", description);
        assertEquals(409, conflict.getStatusCode().value(), String.valueOf(conflict.getBody()));
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.getBody().path("code").asText());

        ResponseEntity<JsonNode> opsTrigger = triggerMockLogisticsEvent(opsRole, store, orderId,
                "t10-mock-ops-key", "IN_TRANSIT", null);
        assertEquals(200, opsTrigger.getStatusCode().value(), String.valueOf(opsTrigger.getBody()));
        assertEquals("IN_TRANSIT", opsTrigger.getBody().path("data").path("logistics_status").asText());

        assertEquals(400, triggerMockLogisticsEvent(ops, store, orderId, "t10-mock-bad-1",
                "CREATED", null).getStatusCode().value());
        assertEquals("event_code", triggerMockLogisticsEvent(ops, store, orderId, "t10-mock-bad-2",
                "CREATED", null).getBody().path("details").path("field").asText());
        assertEquals(400, triggerMockLogisticsEvent(ops, store, orderId, "t10-mock-bad-3",
                null, null).getStatusCode().value());
        assertEquals(400, triggerMockLogisticsEvent(ops, store, orderId, "t10-mock-bad-4",
                "OUT_FOR_DELIVERY", "x".repeat(513)).getStatusCode().value());
        assertEquals(400, triggerMockLogisticsEvent(ops, store, orderId, null,
                "OUT_FOR_DELIVERY", null).getStatusCode().value());

        ResponseEntity<JsonNode> csTrigger = triggerMockLogisticsEvent(cs, store, orderId,
                "t10-mock-cs-key", "OUT_FOR_DELIVERY", null);
        assertEquals(403, csTrigger.getStatusCode().value());
        assertEquals("FORBIDDEN", csTrigger.getBody().path("code").asText());
        assertEquals(403, triggerMockLogisticsEvent(approver, store, orderId,
                "t10-mock-appr-key", "OUT_FOR_DELIVERY", null).getStatusCode().value());
        ResponseEntity<JsonNode> nonMemberTrigger = triggerMockLogisticsEvent(nonMember, store,
                orderId, "t10-mock-nonmember-key", "OUT_FOR_DELIVERY", null);
        assertEquals(403, nonMemberTrigger.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", nonMemberTrigger.getBody().path("code").asText());

        HttpHeaders missingStore = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), ops.token(),
                null, null);
        missingStore.set("Idempotency-Key", "t10-mock-nostore-key");
        ResponseEntity<JsonNode> missingStoreResp = TestHttpSupport.post(restTemplate,
                url("/api/ops/orders/" + orderId + "/logistics/mock-event"),
                TestHttpSupport.map("event_code", "OUT_FOR_DELIVERY"), missingStore);
        assertEquals(403, missingStoreResp.getStatusCode().value());
        assertEquals("FORBIDDEN", missingStoreResp.getBody().path("code").asText());
        assertEquals(401, TestHttpSupport.post(restTemplate,
                url("/api/ops/orders/" + orderId + "/logistics/mock-event"),
                TestHttpSupport.map("event_code", "OUT_FOR_DELIVERY"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, store))
                .getStatusCode().value());

        ResponseEntity<JsonNode> foreign = triggerMockLogisticsEvent(foreignOps, foreignStore,
                orderId, "t10-mock-foreign-key", "OUT_FOR_DELIVERY", null);
        assertEquals(403, foreign.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", foreign.getBody().path("code").asText());
        assertTrue(count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'CROSS_STORE_ACCESS_DENIED'", store) >= 1);

        PaidSetup unshipped = createPaidOrder(user, "Mock Unshipped", 1900, 1, 10);
        TestUser unshippedOps = newOpsUser(unshipped.store(), "STORE_ADMIN", "mock_unshipped_ops");
        ResponseEntity<JsonNode> noLogistics = triggerMockLogisticsEvent(unshippedOps,
                unshipped.store(), unshipped.order().orderId(), "t10-mock-nolog-1",
                "PICKED_UP", null);
        assertEquals(404, noLogistics.getStatusCode().value());
        assertEquals("NOT_FOUND", noLogistics.getBody().path("code").asText());
        assertEquals(404, triggerMockLogisticsEvent(ops, store, UuidV7.nextString(),
                "t10-mock-unknown-1", "PICKED_UP", null).getStatusCode().value());
        assertEquals(404, triggerMockLogisticsEvent(ops, store, "not-a-uuid",
                "t10-mock-unknown-2", "PICKED_UP", null).getStatusCode().value());

        // Runtime property gate -> 404 + mock_logistics null.
        logisticsProperties.setMockTriggerEnabled(false);
        try {
            ResponseEntity<JsonNode> disabled = triggerMockLogisticsEvent(ops, store, orderId,
                    "t10-mock-disabled-1", "OUT_FOR_DELIVERY", null);
            assertEquals(404, disabled.getStatusCode().value());
            assertEquals("NOT_FOUND", disabled.getBody().path("code").asText());
            assertTrue(opsGet(ops, store, "/api/ops/orders/" + orderId + "/logistics")
                    .getBody().path("data").path("mock_logistics").isNull());
            assertTrue(ownerGet(user, "/api/mall/orders/" + orderId + "/logistics")
                    .getBody().path("data").path("mock_logistics").isNull());
        } finally {
            logisticsProperties.setMockTriggerEnabled(true);
        }

        // Environment gate -> 404 + mock_logistics null.
        authProperties.setEnvironment("prod");
        try {
            assertEquals(404, triggerMockLogisticsEvent(ops, store, orderId,
                    "t10-mock-prod-1", "OUT_FOR_DELIVERY", null).getStatusCode().value());
            assertTrue(opsGet(ops, store, "/api/ops/orders/" + orderId + "/logistics")
                    .getBody().path("data").path("mock_logistics").isNull());
        } finally {
            authProperties.setEnvironment("test");
        }

        // Non-mock adapter -> 404 + mock_logistics null.
        logisticsProperties.setAdapter("external");
        try {
            assertEquals(404, triggerMockLogisticsEvent(ops, store, orderId,
                    "t10-mock-adapter-1", "OUT_FOR_DELIVERY", null).getStatusCode().value());
            assertTrue(opsGet(ops, store, "/api/ops/orders/" + orderId + "/logistics")
                    .getBody().path("data").path("mock_logistics").isNull());
        } finally {
            logisticsProperties.setAdapter("mock");
        }
        assertTrue(opsGet(ops, store, "/api/ops/orders/" + orderId + "/logistics")
                .getBody().path("data").path("mock_logistics").path("available").asBoolean());
    }

    @Test
    void opsOrdersListDetailLogisticsPermissionsFiltersAndCrossStoreAudit() {
        TestUser user = newUser("ops_orders");
        String store = newStore("Ops Orders Store");
        String category = newCategory("Ops Orders Category");
        setPaymentOrderConfig(store, 30, 1000, 9900, 5, 24);
        ProductSku product = newOnlineProduct(store, category, "Ops Orders Product", 1800, 50);

        OrderFixture o1 = createOrder(user, store, product, 1);
        paySuccess(user, o1.orderId());
        OrderFixture o2 = createOrder(user, store, product, 1);
        paySuccess(user, o2.orderId());
        OrderFixture o3 = createOrder(user, store, product, 1);
        paySuccess(user, o3.orderId());
        setOrderRiskLevel(o1.orderId(), "HIGH");
        setOrderRiskLevel(o2.orderId(), "LOW");
        setOrderRiskLevel(o3.orderId(), "MEDIUM");
        String refundId = insertRefund(store, o3.orderId(), user.id(), "APPROVED");

        TestUser cs = newOpsUser(store, "CS", "ops_orders_cs");
        String foreignStore = newStore("Ops Orders Foreign");
        TestUser foreignOps = newOpsUser(foreignStore, "STORE_ADMIN", "ops_orders_foreign");
        TestUser outsider = newUser("ops_orders_outsider");

        ResponseEntity<JsonNode> list = opsGet(cs, store, "/api/ops/orders");
        assertEquals(200, list.getStatusCode().value(), String.valueOf(list.getBody()));
        JsonNode page = list.getBody().path("data");
        assertEquals(3, page.path("total").asInt());
        assertEquals(1, page.path("page").asInt());
        assertEquals(20, page.path("page_size").asInt());
        assertEquals(3, page.path("items").size());
        Map<String, JsonNode> summaries = new LinkedHashMap<>();
        for (JsonNode item : page.path("items")) {
            summaries.put(item.path("id").asText(), item);
            assertFalse(item.has("items"));
            assertFalse(item.has("payments"));
            assertFalse(item.has("refunds"));
            assertFalse(item.has("reviews"));
            assertFalse(item.has("shipping_address_json"));
            assertTrue(item.has("latest_payment"));
            assertEquals("SUCCEEDED", item.path("latest_payment").path("status").asText());
            assertTrue(item.has("has_active_refund"));
        }
        assertEquals(3, summaries.size());
        assertTrue(summaries.get(o3.orderId()).path("has_active_refund").asBoolean());
        assertFalse(summaries.get(o1.orderId()).path("has_active_refund").asBoolean());
        assertEquals("HIGH", summaries.get(o1.orderId()).path("risk_level").asText());

        ResponseEntity<JsonNode> statusFilter = opsGet(cs, store,
                "/api/ops/orders?status=PAID");
        assertEquals(3, statusFilter.getBody().path("data").path("total").asInt());
        ResponseEntity<JsonNode> riskFilter = opsGet(cs, store,
                "/api/ops/orders?risk_level=HIGH");
        assertEquals(1, riskFilter.getBody().path("data").path("total").asInt());
        assertEquals(o1.orderId(), riskFilter.getBody().path("data").path("items").get(0)
                .path("id").asText());
        assertEquals(1, opsGet(cs, store, "/api/ops/orders?risk_level=LOW")
                .getBody().path("data").path("total").asInt());
        assertEquals(1, opsGet(cs, store, "/api/ops/orders?risk_level=MEDIUM")
                .getBody().path("data").path("total").asInt());

        ResponseEntity<JsonNode> paged = opsGet(cs, store,
                "/api/ops/orders?sort=created_at&page=1&page_size=2");
        assertEquals(3, paged.getBody().path("data").path("total").asInt());
        assertEquals(2, paged.getBody().path("data").path("items").size());
        assertEquals(2, paged.getBody().path("data").path("page_size").asInt());
        ResponseEntity<JsonNode> page2 = opsGet(cs, store,
                "/api/ops/orders?sort=created_at&page=2&page_size=2");
        assertEquals(1, page2.getBody().path("data").path("items").size());
        assertEquals(2, page2.getBody().path("data").path("page").asInt());

        assertEquals(0, opsGet(cs, store, "/api/ops/orders?from=2099-01-01T00:00:00Z")
                .getBody().path("data").path("total").asInt());
        assertEquals(0, opsGet(cs, store, "/api/ops/orders?to=2000-01-01T00:00:00Z")
                .getBody().path("data").path("total").asInt());
        assertEquals(400, opsGet(cs, store, "/api/ops/orders?status=UNKNOWN")
                .getStatusCode().value());
        assertEquals(400, opsGet(cs, store, "/api/ops/orders?risk_level=NONE")
                .getStatusCode().value());
        assertEquals(400, opsGet(cs, store, "/api/ops/orders?sort=updated_at")
                .getStatusCode().value());
        assertEquals(400, opsGet(cs, store, "/api/ops/orders?page=0")
                .getStatusCode().value());
        assertEquals(400, opsGet(cs, store, "/api/ops/orders?page_size=101")
                .getStatusCode().value());
        assertEquals(400, opsGet(cs, store,
                "/api/ops/orders?from=2026-02-01T00:00:00Z&to=2026-01-01T00:00:00Z")
                .getStatusCode().value());
        assertEquals(400, opsGet(cs, store,
                "/api/ops/orders?from=2024-01-01T00:00:00Z&to=2026-01-01T00:00:00Z")
                .getStatusCode().value());

        // Detail includes items/payments/refunds/reviews/address; summary omitted them.
        ResponseEntity<JsonNode> detail = opsGet(cs, store, "/api/ops/orders/" + o3.orderId());
        assertEquals(200, detail.getStatusCode().value(), String.valueOf(detail.getBody()));
        JsonNode detailData = detail.getBody().path("data");
        assertEquals(o3.orderId(), detailData.path("id").asText());
        assertEquals(1, detailData.path("items").size());
        assertEquals(1, detailData.path("payments").size());
        assertEquals(1, detailData.path("refunds").size());
        assertEquals(refundId, detailData.path("refunds").get(0).path("id").asText());
        assertEquals("APPROVED", detailData.path("refunds").get(0).path("status").asText());
        assertTrue(detailData.path("reviews").isArray());
        assertEquals(0, detailData.path("reviews").size());
        assertTrue(detailData.path("shipping_address_json").isObject());
        assertEquals("13800138000",
                detailData.path("shipping_address_json").path("phone").asText());
        assertTrue(detailData.path("has_active_refund").asBoolean());
        assertEquals("SUCCEEDED", detailData.path("latest_payment").path("status").asText());

        jdbcTemplate.update("UPDATE refunds SET status = 'CANCELLED' WHERE id = ?", refundId);
        JsonNode afterCancel = opsGet(cs, store, "/api/ops/orders/" + o3.orderId())
                .getBody().path("data");
        assertFalse(afterCancel.path("has_active_refund").asBoolean());

        // Cross-store and missing-store authorization.
        ResponseEntity<JsonNode> cross = opsGet(foreignOps, foreignStore,
                "/api/ops/orders/" + o1.orderId());
        assertEquals(403, cross.getStatusCode().value(), String.valueOf(cross.getBody()));
        assertEquals("CROSS_STORE_ACCESS", cross.getBody().path("code").asText());
        assertTrue(count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'CROSS_STORE_ACCESS_DENIED'", store) >= 1);
        HttpHeaders noStore = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), cs.token(), null,
                null);
        assertEquals(403, TestHttpSupport.get(restTemplate, url("/api/ops/orders"), noStore)
                .getStatusCode().value());
        assertEquals(403, TestHttpSupport.get(restTemplate, url("/api/ops/orders"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), outsider.token(), null, store))
                .getStatusCode().value());
        assertEquals(401, TestHttpSupport.get(restTemplate, url("/api/ops/orders"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, store))
                .getStatusCode().value());
        assertEquals(404, opsGet(cs, store, "/api/ops/orders/" + UuidV7.nextString())
                .getStatusCode().value());
        assertEquals(404, opsGet(cs, store, "/api/ops/orders/not-a-uuid")
                .getStatusCode().value());

        // Operations logistics query for unshipped order -> 404; shipped order -> 200.
        assertEquals(404, opsGet(cs, store, "/api/ops/orders/" + o1.orderId() + "/logistics")
                .getStatusCode().value());
        TestUser ops = newOpsUser(store, "OPS", "ops_orders_ops");
        assertEquals(200, shipOrder(ops, store, o2.orderId(), "t10-ops-order-ship-1", null)
                .getStatusCode().value());
        ResponseEntity<JsonNode> shippedLogistics = opsGet(cs, store,
                "/api/ops/orders/" + o2.orderId() + "/logistics");
        assertEquals(200, shippedLogistics.getStatusCode().value(),
                String.valueOf(shippedLogistics.getBody()));
        assertEquals("ORIGINAL", shippedLogistics.getBody().path("data").path("shipment_type")
                .asText());
        ResponseEntity<JsonNode> listAfterShip = opsGet(cs, store,
                "/api/ops/orders?status=SHIPPED");
        assertEquals(1, listAfterShip.getBody().path("data").path("total").asInt());
        assertEquals(o2.orderId(), listAfterShip.getBody().path("data").path("items").get(0)
                .path("id").asText());
    }

    private void paySuccess(TestUser user, String orderId) {
        String suffix = UuidV7.nextString().substring(0, 8);
        assertEquals(200, payOrder(user, orderId, "t10-ops-pay-" + suffix).getStatusCode().value());
        assertEquals(200, mockCallback(user, orderId, "t10-ops-cb-" + suffix, "SUCCESS")
                .getStatusCode().value());
    }
}
