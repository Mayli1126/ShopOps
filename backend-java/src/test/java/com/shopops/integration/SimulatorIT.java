package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.config.AuthProperties;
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
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestPropertySource(properties = "shopops.test.mock-action-handlers=false")
class SimulatorIT extends Batch2TestBase {

    @Autowired
    private AuthProperties authProperties;

    private final List<String> resetBatchIds = new ArrayList<>();

    @AfterEach
    void cleanSimulatorFixture() {
        for (String storeId : new ArrayList<>(createdStoreIds)) {
            jdbcTemplate.update("DELETE FROM payments WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM logistics_events WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM logistics WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM inventory_logs WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM flash_sale_records WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM flash_sale_items WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM flash_sale_activities WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM coupon_usages WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM user_coupons WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM coupons WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store_configs WHERE store_id = ?", storeId);
        }
        for (String batchId : resetBatchIds) {
            jdbcTemplate.update("DELETE FROM reset_batches WHERE batch_id = ?", batchId);
        }
        authProperties.setEnvironment("test");
    }

    @Test
    void resetOnlyDemoIsReproducibleAndAgentResultDrivesStatus() {
        TestUser platform = newPlatformAdmin();
        TestUser owner = newDirectUser("sim_owner", "店铺管理员");
        String demoStore = insertStoreDirect(owner.id(), "演示重置店", "DEMO", null);
        String evalStore = insertStoreDirect(owner.id(), "评测隔离店", "EVAL", UuidV7.nextString());
        // Existing EVAL data must never be touched by reset.
        String evalProduct = UuidV7.nextString();
        String evalOrder = UuidV7.nextString();
        insertEvaluationFixtures(evalStore, evalProduct, evalOrder);
        // Old DEMO data should be cleared and replaced by deterministic seed.
        String oldDemoProduct = UuidV7.nextString();
        insertEvaluationFixtures(demoStore, oldDemoProduct, null);

        String batch1 = "sim-reset-" + UuidV7.nextString();
        resetBatchIds.add(batch1);
        ResponseEntity<JsonNode> reset1 = simulatorPost(platform,
                "/api/ops/simulator/reset",
                TestHttpSupport.map("batch_id", batch1, "scope", "DEMO",
                        "store_ids", List.of(demoStore)), false);
        assertEquals(202, reset1.getStatusCode().value(), String.valueOf(reset1.getBody()));
        JsonNode batch1Data = reset1.getBody().path("data");
        assertEquals(batch1, batch1Data.path("batch_id").asText());
        assertEquals("AGENT_PENDING", batch1Data.path("status").asText());
        assertEquals("DEMO", batch1Data.path("scope").asText());
        assertTrue(batch1Data.path("phase_a_started_at").isTextual(), batch1Data.toString());
        assertTrue(batch1Data.path("phase_a_finished_at").isTextual());

        assertEquals(5000, count("SELECT COUNT(*) FROM orders WHERE store_id = ?", demoStore));
        assertEquals(10000, count("SELECT COUNT(*) FROM order_items WHERE store_id = ?", demoStore));
        assertEquals(0, count("SELECT COUNT(*) FROM products WHERE id = ?", oldDemoProduct));
        assertEquals(1, count("SELECT COUNT(*) FROM products WHERE id = ?", evalProduct));
        assertEquals(1, count("SELECT COUNT(*) FROM orders WHERE id = ? AND store_id = ?", evalOrder, evalStore));
        assertEquals(1, count("SELECT COUNT(*) FROM stores WHERE id = ? AND store_type = 'EVAL'", evalStore));
        assertTrue(count("SELECT COUNT(*) FROM ad_campaigns WHERE store_id = ?", demoStore) > 0);
        assertTrue(count("SELECT COUNT(*) FROM support_tickets WHERE store_id = ?", demoStore) > 0);
        assertTrue(count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ?", demoStore) > 0);
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'SIMULATOR_RESET_PHASE_A' AND biz_id = ?", demoStore,
                batch1Data.path("id").asText()));

        ResponseEntity<JsonNode> status = simulatorGet(platform,
                "/api/ops/simulator/reset-status?batch_id=" + batch1);
        assertEquals(200, status.getStatusCode().value(), String.valueOf(status.getBody()));
        assertEquals("AGENT_PENDING", status.getBody().path("data").path("status").asText());

        // EVAL store cannot be selected for DEMO reset.
        ResponseEntity<JsonNode> badSelect = simulatorPost(platform, "/api/ops/simulator/reset",
                TestHttpSupport.map("batch_id", "sim-eval-reject-" + UuidV7.nextString(),
                        "scope", "DEMO", "store_ids", List.of(evalStore)), false);
        assertEquals(403, badSelect.getStatusCode().value(), String.valueOf(badSelect.getBody()));
        // Wrong scope rejected.
        assertEquals(400, simulatorPost(platform, "/api/ops/simulator/reset",
                TestHttpSupport.map("batch_id", "sim-bad-scope-" + UuidV7.nextString(),
                        "scope", "EVAL")).getStatusCode().value());
        // Wrong service token rejected.
        ResponseEntity<JsonNode> wrongToken = simulatorPost(platform,
                "/api/ops/simulator/reset/" + batch1 + "/agent-result",
                TestHttpSupport.map("phase", "AGENT", "result", "SUCCESS"), true);
        assertEquals(403, wrongToken.getStatusCode().value(), String.valueOf(wrongToken.getBody()));

        // Agent FAILED keeps AGENT_PENDING (half reset), with error_json.
        ResponseEntity<JsonNode> failed = simulatorPost(platform,
                "/api/ops/simulator/reset/" + batch1 + "/agent-result",
                TestHttpSupport.map("phase", "AGENT", "result", "FAILED",
                        "error_summary", "agent cleanup failed"), false);
        assertEquals(200, failed.getStatusCode().value(), String.valueOf(failed.getBody()));
        assertEquals("AGENT_PENDING", failed.getBody().path("data").path("status").asText());
        assertEquals("agent cleanup failed",
                failed.getBody().path("data").path("error_json").path("error_summary").asText());
        assertEquals("AGENT_PENDING", simulatorGet(platform,
                "/api/ops/simulator/reset-status?batch_id=" + batch1).getBody()
                .path("data").path("status").asText());

        // Agent SUCCESS -> COMPLETED; repeat SUCCESS idempotent; conflict FAILED after complete.
        ResponseEntity<JsonNode> completed = simulatorPost(platform,
                "/api/ops/simulator/reset/" + batch1 + "/agent-result",
                TestHttpSupport.map("phase", "AGENT", "result", "SUCCESS"), false);
        assertEquals(200, completed.getStatusCode().value(), String.valueOf(completed.getBody()));
        assertEquals("COMPLETED", completed.getBody().path("data").path("status").asText());
        assertTrue(completed.getBody().path("data").path("phase_b_finished_at").isTextual());
        assertTrue(completed.getBody().path("data").path("error_json").isNull());
        ResponseEntity<JsonNode> repeat = simulatorPost(platform,
                "/api/ops/simulator/reset/" + batch1 + "/agent-result",
                TestHttpSupport.map("phase", "AGENT", "result", "SUCCESS"), false);
        assertEquals(200, repeat.getStatusCode().value());
        assertEquals("COMPLETED", repeat.getBody().path("data").path("status").asText());
        assertEquals(409, simulatorPost(platform,
                "/api/ops/simulator/reset/" + batch1 + "/agent-result",
                TestHttpSupport.map("phase", "AGENT", "result", "FAILED")).getStatusCode().value());

        // Same batch id is idempotent and does not rerun reset.
        jdbcTemplate.update("INSERT INTO orders (id, store_id, user_id, order_source, status, "
                + "risk_level, total_item_cents, discount_cents, freight_cents, payable_cents, "
                + "refunded_cents, coupon_id, coupon_discount_cents, shipping_address_json, "
                + "payment_deadline_at, version, created_at, updated_at) VALUES (?, ?, ?, 'NORMAL', "
                + "'COMPLETED', 'NONE', 100, 0, 0, 100, 0, NULL, 0, '{}', ?, 0, NOW(3), NOW(3))",
                UuidV7.nextString(), demoStore, UuidV7.nextString(),
                Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).plusHours(1)));
        ResponseEntity<JsonNode> sameBatch = simulatorPost(platform, "/api/ops/simulator/reset",
                TestHttpSupport.map("batch_id", batch1, "scope", "DEMO",
                        "store_ids", List.of(demoStore)), false);
        assertEquals(202, sameBatch.getStatusCode().value());
        assertEquals(5001, count("SELECT COUNT(*) FROM orders WHERE store_id = ?", demoStore));

        // Repro second reset: deterministic ids/counts/amounts reproduce.
        Map<String, Object> firstSample = jdbcTemplate.queryForMap(
                "SELECT id, total_item_cents, payable_cents, status FROM orders WHERE store_id = ? "
                        + "ORDER BY id ASC LIMIT 1", demoStore);
        String batch2 = "sim-reset-" + UuidV7.nextString();
        resetBatchIds.add(batch2);
        ResponseEntity<JsonNode> reset2 = simulatorPost(platform, "/api/ops/simulator/reset",
                TestHttpSupport.map("batch_id", batch2, "scope", "DEMO",
                        "store_ids", List.of(demoStore)), false);
        assertEquals(202, reset2.getStatusCode().value(), String.valueOf(reset2.getBody()));
        assertEquals(5000, count("SELECT COUNT(*) FROM orders WHERE store_id = ?", demoStore));
        assertEquals(10000, count("SELECT COUNT(*) FROM order_items WHERE store_id = ?", demoStore));
        Map<String, Object> secondSample = jdbcTemplate.queryForMap(
                "SELECT id, total_item_cents, payable_cents, status FROM orders WHERE store_id = ? "
                        + "ORDER BY id ASC LIMIT 1", demoStore);
        assertEquals(firstSample, secondSample);
        assertEquals(1, count("SELECT COUNT(*) FROM products WHERE id = ?", evalProduct));
        assertEquals(1, count("SELECT COUNT(*) FROM orders WHERE id = ? AND store_id = ?", evalOrder, evalStore));

        // Environment eval forbids reset.
        authProperties.setEnvironment("eval");
        assertEquals(403, simulatorPost(platform, "/api/ops/simulator/reset",
                TestHttpSupport.map("batch_id", "sim-env-eval-" + UuidV7.nextString(),
                        "scope", "DEMO", "store_ids", List.of(demoStore))).getStatusCode().value());
    }

    @Test
    void injectNineTypesDetectedAndStoreConfigPermissionsValidation() {
        TestUser platform = newPlatformAdmin();
        TestUser owner = newDirectUser("inj_owner", "店铺管理员");
        String demoStore = insertStoreDirect(owner.id(), "注入演示店", "DEMO", null);
        TestUser ops = newMember(demoStore, "inj_ops", "OPS", "运营");
        TestUser cs = newMember(demoStore, "inj_cs", "CS", "客服");

        List<String> types = List.of("LOW_STOCK", "OUT_OF_STOCK", "STOCK_INCONSISTENT",
                "PAYMENT_TIMEOUT", "LOGISTICS_STALL", "AD_SPEND_SPIKE_NO_CONVERSION",
                "REFUND_SURGE", "SUPPORT_COMPLAINT_BURST", "STATE_INCONSISTENT");
        for (String type : types) {
            ResponseEntity<JsonNode> injected = simulatorPost(platform, "/api/ops/simulator/inject",
                    TestHttpSupport.map("store_id", demoStore, "type", type));
            assertEquals(202, injected.getStatusCode().value(), type + ": " + injected.getBody());
            assertEquals("ACCEPTED", injected.getBody().path("data").path("status").asText());
            assertNotNull(injected.getBody().path("data").path("trace_id").asText());
            assertFalse(injected.getBody().path("data").path("trace_id").asText().isBlank());
        }
        assertEquals(9, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'SIMULATOR_INJECTED'", demoStore));
        // No fake paid/refunded state.
        assertEquals(0, count("SELECT COUNT(*) FROM payments WHERE store_id = ? AND status = 'SUCCEEDED'",
                demoStore));
        assertEquals(0, count("SELECT COUNT(*) FROM refunds WHERE store_id = ? AND status = 'SUCCEEDED'",
                demoStore));
        assertEquals(0, count("SELECT COUNT(*) FROM orders WHERE store_id = ? AND paid_at IS NOT NULL",
                demoStore));
        assertEquals(10, count("SELECT COUNT(*) FROM refunds WHERE store_id = ? "
                + "AND status = 'PENDING_APPROVAL'", demoStore));
        assertEquals(0, count("SELECT COUNT(*) FROM orders WHERE store_id = ? AND status IN ('PAID','COMPLETED')",
                demoStore));

        // Inventory alerts detect LOW_STOCK, OUT_OF_STOCK, INVENTORY_INCONSISTENT.
        JsonNode alerts = opsGet(demoStore, owner, "/api/ops/inventory/alerts?page_size=100")
                .getBody().path("data").path("items");
        Set<String> alertTypes = new HashSet<>();
        for (JsonNode alert : alerts) {
            alertTypes.add(alert.path("alert_type").asText());
        }
        assertTrue(alertTypes.contains("LOW_STOCK"), String.valueOf(alertTypes));
        assertTrue(alertTypes.contains("OUT_OF_STOCK"), String.valueOf(alertTypes));
        assertTrue(alertTypes.contains("INVENTORY_INCONSISTENT"), String.valueOf(alertTypes));

        // Ad anomaly scan detects NO_CONVERSION_SPEND.
        JsonNode adAnomalies = opsGet(demoStore, owner, "/api/ops/ads/anomalies?page_size=100")
                .getBody().path("data").path("items");
        Set<String> adTypes = new HashSet<>();
        for (JsonNode item : adAnomalies) {
            adTypes.add(item.path("anomaly_type").asText());
        }
        assertTrue(adTypes.contains("NO_CONVERSION_SPEND"), String.valueOf(adTypes));

        // Order anomaly scan detects payment timeout, logistics stall, refund surge, state inconsistent.
        ResponseEntity<JsonNode> scan = opsPost(demoStore, ops, "/api/ops/order-anomalies/scan", Map.of());
        assertEquals(202, scan.getStatusCode().value(), String.valueOf(scan.getBody()));
        JsonNode tickets = opsGet(demoStore, owner, "/api/ops/order-anomalies?page_size=100")
                .getBody().path("data").path("items");
        Set<String> anomalyTypes = new HashSet<>();
        for (JsonNode ticket : tickets) {
            anomalyTypes.add(ticket.path("anomaly_type").asText());
        }
        assertTrue(anomalyTypes.contains("PAYMENT_EXCEPTION"), String.valueOf(anomalyTypes));
        assertTrue(anomalyTypes.contains("LOGISTICS_STALLED"), String.valueOf(anomalyTypes));
        assertTrue(anomalyTypes.contains("REFUND_SURGE"), String.valueOf(anomalyTypes));
        assertTrue(anomalyTypes.contains("STATE_INCONSISTENCY"), String.valueOf(anomalyTypes));

        // Support complaint burst detected via support tickets query.
        JsonNode supportList = opsGet(demoStore, owner,
                "/api/ops/support/tickets?intent=COMPLAINT&status=OPEN&priority=P1&page_size=100")
                .getBody().path("data");
        assertTrue(supportList.path("total").asInt() >= 10, String.valueOf(supportList));

        // REAL store and invalid inputs rejected.
        TestUser realOwner = newDirectUser("inj_real", "真实店主");
        String realStore = insertStoreDirect(realOwner.id(), "真实店铺", "REAL", null);
        assertEquals(403, simulatorPost(platform, "/api/ops/simulator/inject",
                TestHttpSupport.map("store_id", realStore, "type", "LOW_STOCK")).getStatusCode().value());
        assertEquals(404, simulatorPost(platform, "/api/ops/simulator/inject",
                TestHttpSupport.map("store_id", UuidV7.nextString(), "type", "LOW_STOCK")).getStatusCode().value());
        assertEquals(400, simulatorPost(platform, "/api/ops/simulator/inject",
                TestHttpSupport.map("store_id", demoStore, "type", "BAD_TYPE")).getStatusCode().value());
        // Non platform admin blocked by security (no X-Store-Id for simulator path).
        assertEquals(403, simulatorPost(owner, "/api/ops/simulator/inject",
                TestHttpSupport.map("store_id", demoStore, "type", "LOW_STOCK")).getStatusCode().value());

        // Store configs: defaults, merge, version increment, audit, validation, permissions.
        ResponseEntity<JsonNode> defaultOrder = opsGet(demoStore, cs, "/api/ops/store-configs/ORDER");
        assertEquals(200, defaultOrder.getStatusCode().value(), String.valueOf(defaultOrder.getBody()));
        assertEquals(0, defaultOrder.getBody().path("data").path("version").asLong());
        assertEquals(30, defaultOrder.getBody().path("data").path("config_json")
                .path("payment_timeout_minutes").asInt());
        JsonNode configList = opsGet(demoStore, cs, "/api/ops/store-configs").getBody().path("data");
        assertTrue(configList.path("total").asInt() >= 12);
        assertEquals(400, opsGet(demoStore, owner, "/api/ops/store-configs/BAD").getStatusCode().value());
        assertEquals(403, opsPut(demoStore, ops, "/api/ops/store-configs/ORDER",
                Map.of("config_json", Map.of("payment_timeout_minutes", 45))).getStatusCode().value());
        assertEquals(403, opsPut(demoStore, cs, "/api/ops/store-configs/ORDER",
                Map.of("config_json", Map.of("payment_timeout_minutes", 45))).getStatusCode().value());

        ResponseEntity<JsonNode> updated = opsPut(demoStore, owner,
                "/api/ops/store-configs/ORDER",
                Map.of("config_json", Map.of("payment_timeout_minutes", 45)));
        assertEquals(200, updated.getStatusCode().value(), String.valueOf(updated.getBody()));
        assertEquals(1, updated.getBody().path("data").path("version").asLong());
        assertEquals(45, updated.getBody().path("data").path("config_json")
                .path("payment_timeout_minutes").asInt());
        assertEquals(1000, updated.getBody().path("data").path("config_json")
                .path("freight_flat_cents").asInt());
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'STORE_CONFIG_UPDATED' AND biz_id = 'ORDER'", demoStore));

        assertEquals(400, opsPut(demoStore, owner, "/api/ops/store-configs/ORDER",
                Map.of("config_json", Map.of("payment_timeout_minutes", 0))).getStatusCode().value());
        assertEquals(400, opsPut(demoStore, owner, "/api/ops/store-configs/ORDER",
                Map.of("config_json", Map.of("unknown_key", 1))).getStatusCode().value());
        assertEquals(400, opsPut(demoStore, owner, "/api/ops/store-configs/ORDER",
                Map.of("config_json", Map.of("payment_timeout_minutes", "bad"))).getStatusCode().value());
        assertEquals(400, opsPut(demoStore, owner, "/api/ops/store-configs/ORDER",
                Map.of("config_json", Map.of("freight_flat_cents", -1))).getStatusCode().value());
        ResponseEntity<JsonNode> afterInvalid = opsGet(demoStore, owner,
                "/api/ops/store-configs/ORDER");
        assertEquals(1, afterInvalid.getBody().path("data").path("version").asLong());
        assertEquals(45, afterInvalid.getBody().path("data").path("config_json")
                .path("payment_timeout_minutes").asInt());

        ResponseEntity<JsonNode> second = opsPut(demoStore, owner,
                "/api/ops/store-configs/ORDER",
                Map.of("config_json", Map.of("freight_flat_cents", 500)));
        assertEquals(200, second.getStatusCode().value(), String.valueOf(second.getBody()));
        assertEquals(2, second.getBody().path("data").path("version").asLong());
        assertEquals(45, second.getBody().path("data").path("config_json")
                .path("payment_timeout_minutes").asInt());
        assertEquals(500, second.getBody().path("data").path("config_json")
                .path("freight_flat_cents").asInt());
        // Config change does not mutate business state.
        assertEquals(1, count("SELECT COUNT(*) FROM store_configs WHERE store_id = ? "
                + "AND config_type = 'ORDER' AND version = 2", demoStore));

        // Invalid threshold on INVENTORY and range on ANOMALY rejected.
        assertEquals(400, opsPut(demoStore, owner, "/api/ops/store-configs/INVENTORY",
                Map.of("config_json", Map.of("inventory_safety_stock", -1))).getStatusCode().value());
        assertEquals(400, opsPut(demoStore, owner, "/api/ops/store-configs/ANOMALY",
                Map.of("config_json", Map.of("refund_surge_rate", 2.0))).getStatusCode().value());
        ResponseEntity<JsonNode> anomalyUpdated = opsPut(demoStore, owner,
                "/api/ops/store-configs/ANOMALY",
                Map.of("config_json", Map.of("refund_surge_rate", 0.5)));
        assertEquals(200, anomalyUpdated.getStatusCode().value(), String.valueOf(anomalyUpdated.getBody()));
        assertEquals(0.5, anomalyUpdated.getBody().path("data").path("config_json")
                .path("refund_surge_rate").asDouble(), 0.0001);
    }

    private String insertStoreDirect(String ownerId, String name, String storeType, String evalRunId) {
        String id = UuidV7.nextString();
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC));
        jdbcTemplate.update("INSERT INTO stores (id, owner_id, name, timezone, status, store_type, "
                        + "seed_version, eval_run_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'Asia/Shanghai', 'ACTIVE', ?, NULL, ?, ?, ?)",
                id, ownerId, name, storeType, evalRunId, now, now);
        createdStoreIds.add(id);
        jdbcTemplate.update("INSERT INTO store_members (id, store_id, user_id, role, status, "
                        + "created_at, updated_at) VALUES (?, ?, ?, 'STORE_ADMIN', 'ACTIVE', ?, ?)",
                UuidV7.nextString(), id, ownerId, now, now);
        return id;
    }

    private void insertEvaluationFixtures(String storeId, String productId, String orderId) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC));
        String categoryId = jdbcTemplate.queryForList(
                "SELECT id FROM categories LIMIT 1", String.class).stream().findFirst()
                .orElseGet(() -> {
                    String cid = UuidV7.nextString();
                    jdbcTemplate.update("INSERT INTO categories (id, name, parent_id, sort_no, "
                            + "status, created_at, updated_at) VALUES (?, 'eval-cat', NULL, 0, "
                            + "'ACTIVE', ?, ?)", cid, now, now);
                    return cid;
                });
        jdbcTemplate.update("INSERT INTO products (id, store_id, spu_code, category_id, title, "
                        + "status, current_version_no, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, '隔离商品', 'ONLINE', 1, 0, ?, ?)",
                productId, storeId, "SPU-" + productId, categoryId, now, now);
        if (orderId != null) {
            jdbcTemplate.update("INSERT INTO orders (id, store_id, user_id, order_source, status, "
                            + "risk_level, total_item_cents, discount_cents, freight_cents, "
                            + "payable_cents, refunded_cents, coupon_id, coupon_discount_cents, "
                            + "shipping_address_json, payment_deadline_at, version, created_at, "
                            + "updated_at) VALUES (?, ?, ?, 'NORMAL', 'COMPLETED', 'NONE', 100, 0, "
                            + "0, 100, 0, NULL, 0, '{}', ?, 0, ?, ?)",
                    orderId, storeId, UuidV7.nextString(), now, now, now);
        }
    }

    private ResponseEntity<JsonNode> simulatorPost(TestUser user, String path, Object body) {
        return simulatorPost(user, path, body, false);
    }

    private ResponseEntity<JsonNode> simulatorPost(TestUser user, String path, Object body,
                                                   boolean wrongToken) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null);
        if (path.endsWith("/agent-result")) {
            headers.set("X-Service-Token", wrongToken ? "wrong-token" : "test-service-token");
        }
        return TestHttpSupport.post(restTemplate, url(path), body, headers);
    }

    private ResponseEntity<JsonNode> simulatorGet(TestUser user, String path) {
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null);
        return TestHttpSupport.get(restTemplate, url(path), headers);
    }
}
