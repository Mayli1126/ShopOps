package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.id.UuidV7;
import com.shopops.support.Batch2TestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvalInternalApiIT extends Batch2TestBase {
    private static final String SERVICE_TOKEN = "test-service-token";
    private static final String CLOCK_ISO = "2026-01-01T00:00:00Z";
    private static final LocalDateTime CLOCK = LocalDateTime.of(2026, 1, 1, 0, 0);
    private final List<String> evalStoreIds = new ArrayList<>();
    private final ObjectMapper testMapper = new ObjectMapper();

    @AfterEach
    void hardCleanupEvalStores() {
        for (String storeId : evalStoreIds) {
            List<String> categories = new ArrayList<>();
            List<String> users = new ArrayList<>();
            String ownerId = null;
            List<String> owners = jdbcTemplate.query(
                    "SELECT owner_id FROM stores WHERE id = ?",
                    (rs, rowNum) -> rs.getString("owner_id"), storeId);
            if (!owners.isEmpty()) {
                ownerId = owners.get(0);
            }
            String manifest = jdbcTemplate.query(
                            "SELECT config_json FROM store_configs WHERE store_id = ? "
                                    + "AND config_type = 'EVAL_FIXTURE'",
                            (rs, rowNum) -> rs.getString("config_json"), storeId)
                    .stream().findFirst().orElse(null);
            if (manifest != null) {
                try {
                    JsonNode node = testMapper.readTree(manifest);
                    for (JsonNode id : node.path("fixture_category_ids")) {
                        categories.add(id.asText());
                    }
                    for (JsonNode id : node.path("fixture_user_ids")) {
                        users.add(id.asText());
                    }
                } catch (Exception ignored) {
                    // best effort cleanup
                }
            }
            for (String table : List.of("products", "product_skus", "product_versions",
                    "product_compliance_checks", "inventory", "inventory_logs",
                    "inventory_policies", "inventory_alerts", "purchase_orders",
                    "purchase_order_receipts", "carts", "cart_items", "orders", "order_items",
                    "product_reviews", "payments", "refunds", "refund_items", "return_orders",
                    "logistics", "logistics_events", "reshipments", "reshipment_items",
                    "flash_sale_activities", "flash_sale_items", "flash_sale_records", "coupons",
                    "user_coupons", "coupon_usages", "ad_campaigns", "ad_metrics_daily",
                    "ad_anomaly_findings", "ad_import_batches", "ad_import_errors",
                    "support_tickets", "support_messages", "notifications", "anomaly_tickets",
                    "anomaly_actions", "approval_requests", "approval_events", "audit_logs",
                    "idempotency_records", "outbox_events", "store_configs", "store_members")) {
                jdbcTemplate.update("DELETE FROM " + table + " WHERE store_id = ?", storeId);
            }
            jdbcTemplate.update("DELETE FROM stores WHERE id = ?", storeId);
            for (String categoryId : categories) {
                jdbcTemplate.update("DELETE FROM categories WHERE id = ?", categoryId);
            }
            if (ownerId != null) {
                users.add(ownerId);
            }
            for (String userId : users) {
                jdbcTemplate.update("DELETE FROM auth_sessions WHERE user_id = ?", userId);
                jdbcTemplate.update("DELETE FROM user_addresses WHERE user_id = ?", userId);
                jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
            }
        }
        evalStoreIds.clear();
    }

    @Test
    void evalStoreFixtureResetVerifyAndCleanupFlow() {
        String evalRunId = UuidV7.nextString();
        ResponseEntity<JsonNode> created = createEvalStore(evalRunId, "T24 评测店铺",
                "eval-seed-v1", "trace-eval-store-create");
        assertEquals(201, created.getStatusCode().value(), String.valueOf(created.getBody()));
        JsonNode storeData = created.getBody().path("data");
        String storeId = storeData.path("store_id").asText();
        evalStoreIds.add(storeId);
        assertEquals("EVAL", storeData.path("store_type").asText());
        assertEquals(evalRunId, storeData.path("eval_run_id").asText());
        assertTrue(storeId.length() == 36);

        Map<String, Object> storeRow = jdbcTemplate.queryForMap(
                "SELECT owner_id, name, timezone, status, store_type, seed_version, eval_run_id, "
                        + "deleted_at FROM stores WHERE id = ?", storeId);
        assertEquals("EVAL", storeRow.get("store_type"));
        assertEquals("ACTIVE", storeRow.get("status"));
        assertEquals("eval-seed-v1", storeRow.get("seed_version"));
        assertEquals(evalRunId, storeRow.get("eval_run_id"));
        assertEquals("T24 评测店铺", storeRow.get("name"));
        String ownerId = String.valueOf(storeRow.get("owner_id"));
        Map<String, Object> owner = jdbcTemplate.queryForMap(
                "SELECT username, status, platform_role, password_hash FROM users WHERE id = ?",
                ownerId);
        assertEquals("ACTIVE", owner.get("status"));
        assertEquals("NONE", owner.get("platform_role"));
        assertTrue(String.valueOf(owner.get("username")).startsWith("eval_owner_"));
        Map<String, Object> member = jdbcTemplate.queryForMap(
                "SELECT role, status FROM store_members WHERE store_id = ? AND user_id = ?",
                storeId, ownerId);
        assertEquals("STORE_ADMIN", member.get("role"));
        assertEquals("ACTIVE", member.get("status"));
        assertEquals(13, countRows("SELECT COUNT(*) FROM store_configs WHERE store_id = ?", storeId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'EVAL_STORE_CREATED' AND trace_id = 'trace-eval-store-create'",
                storeId));

        // Repeated store creation creates another independent EVAL store.
        ResponseEntity<JsonNode> secondStore = createEvalStore(evalRunId, "T24 评测店铺二",
                null, "trace-eval-store-create-2");
        assertEquals(201, secondStore.getStatusCode().value());
        String secondStoreId = secondStore.getBody().path("data").path("store_id").asText();
        evalStoreIds.add(secondStoreId);
        assertNotEquals(storeId, secondStoreId);

        String suffix = UuidV7.nextString().substring(0, 8);
        Map<String, Object> fixture = richFixture(suffix);
        ResponseEntity<JsonNode> applied = applyFixture(storeId, "case_001", fixture, CLOCK_ISO,
                "trace-eval-fixture-1");
        assertEquals(200, applied.getStatusCode().value(), String.valueOf(applied.getBody()));
        JsonNode refMapNode = applied.getBody().path("data").path("ref_map");
        assertEquals(storeId, applied.getBody().path("data").path("store_id").asText());
        Map<String, String> refs = new LinkedHashMap<>();
        refMapNode.fields().forEachRemaining(e -> refs.put(e.getKey(), e.getValue().asText()));
        for (String key : List.of("cat_main", "buyer", "prod1", "sku1", "pol1", "addr1",
                "cart1", "order1", "item1", "pay1", "approval1", "refund1", "ticket1", "msg1",
                "anom1", "anomact1", "camp1", "metric1", "coupon1", "flash1", "fitem1")) {
            assertTrue(refs.containsKey(key), "missing ref " + key);
            assertTrue(refs.get(key).length() == 36, "invalid uuid for " + key);
        }
        assertEquals(21, refs.keySet().stream().filter(k -> !k.startsWith("auto_")).count());

        String productId = refs.get("prod1");
        String skuId = refs.get("sku1");
        String orderId = refs.get("order1");
        String itemId = refs.get("item1");
        String approvalId = refs.get("approval1");
        assertEquals("ONLINE", jdbcTemplate.queryForObject(
                "SELECT status FROM products WHERE id = ?", String.class, productId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM product_versions WHERE product_id = ? "
                + "AND version_no = 1 AND source = 'EVAL_FIXTURE'", productId));
        assertEquals(50L, jdbcTemplate.queryForObject(
                "SELECT on_hand FROM inventory WHERE store_id = ? AND sku_id = ?", Long.class,
                storeId, skuId));
        assertEquals(15, jdbcTemplate.queryForObject(
                "SELECT safety_stock FROM inventory_policies WHERE store_id = ? AND sku_id = ?",
                Integer.class, storeId, skuId));
        assertEquals(2000L, jdbcTemplate.queryForObject(
                "SELECT total_item_cents FROM orders WHERE id = ?", Long.class, orderId));
        LocalDateTime paidAt = jdbcTemplate.query(
                "SELECT paid_at FROM orders WHERE id = ?",
                rs -> rs.next() ? rs.getTimestamp(1).toLocalDateTime() : null, orderId);
        assertEquals(CLOCK, paidAt);
        assertEquals(2000L, jdbcTemplate.queryForObject(
                "SELECT amount_cents FROM payments WHERE order_id = ?", Long.class, orderId));
        assertEquals("PENDING_APPROVAL", jdbcTemplate.queryForObject(
                "SELECT status FROM refunds WHERE id = ?", String.class, refs.get("refund1")));
        assertEquals(approvalId, jdbcTemplate.queryForObject(
                "SELECT approval_id FROM refunds WHERE id = ?", String.class, refs.get("refund1")));
        Map<String, Object> approvalRow = jdbcTemplate.queryForMap(
                "SELECT approval_mode, action_type, status, agent_run_id, params_hash, requester_user_id "
                        + "FROM approval_requests WHERE id = ?", approvalId);
        assertEquals("APPROVAL", approvalRow.get("approval_mode"));
        assertEquals("CREATE_REFUND", approvalRow.get("action_type"));
        assertEquals("PENDING", approvalRow.get("status"));
        assertEquals(refs.get("buyer"), approvalRow.get("requester_user_id"));
        assertNotNull(approvalRow.get("params_hash"));
        assertEquals(1, countRows("SELECT COUNT(*) FROM support_messages WHERE ticket_id = ? "
                + "AND sender_type = 'USER' AND status = 'SENT'", refs.get("ticket1")));
        assertEquals(orderId, jdbcTemplate.queryForObject(
                "SELECT order_id FROM anomaly_tickets WHERE id = ?", String.class, refs.get("anom1")));
        assertEquals(1, countRows("SELECT COUNT(*) FROM ad_metrics_daily WHERE campaign_id = ?",
                refs.get("camp1")));
        assertEquals("ACTIVE", jdbcTemplate.queryForObject(
                "SELECT status FROM coupons WHERE id = ?", String.class, refs.get("coupon1")));
        assertEquals(5, jdbcTemplate.queryForObject(
                "SELECT activity_stock FROM flash_sale_items WHERE id = ?", Integer.class,
                refs.get("fitem1")));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'EVAL_FIXTURE_APPLIED' AND trace_id = 'trace-eval-fixture-1'",
                storeId));

        // Repeating the same fixture resets data, keeps stable IDs/ref_map and does not stack rows.
        ResponseEntity<JsonNode> reapplied = applyFixture(storeId, "case_001", fixture,
                CLOCK_ISO, "trace-eval-fixture-2");
        assertEquals(200, reapplied.getStatusCode().value(), String.valueOf(reapplied.getBody()));
        JsonNode secondRefs = reapplied.getBody().path("data").path("ref_map");
        refs.forEach((k, v) -> assertEquals(v, secondRefs.path(k).asText(), k));
        assertEquals(1, countRows("SELECT COUNT(*) FROM products WHERE store_id = ?", storeId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM orders WHERE store_id = ?", storeId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM inventory WHERE store_id = ?", storeId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM inventory_policies WHERE store_id = ?", storeId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM support_tickets WHERE store_id = ?", storeId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ?", storeId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM approval_requests WHERE store_id = ?", storeId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM refunds WHERE store_id = ?", storeId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM ad_campaigns WHERE store_id = ?", storeId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM coupons WHERE store_id = ?", storeId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM flash_sale_activities WHERE store_id = ?", storeId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM orders WHERE store_id = ?", storeId));
        assertEquals(50L, jdbcTemplate.queryForObject(
                "SELECT on_hand FROM inventory WHERE store_id = ? AND sku_id = ?", Long.class,
                storeId, skuId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'EVAL_FIXTURE_APPLIED'", storeId));
        // Fixture-created category/user are reset, not duplicated.
        assertEquals(1, countRows("SELECT COUNT(*) FROM categories WHERE id = ?", refs.get("cat_main")));
        assertEquals(1, countRows("SELECT COUNT(*) FROM users WHERE id = ?", refs.get("buyer")));

        // Generic final_business_state verifier passes with true values.
        Map<String, Object> finalState = new LinkedHashMap<>();
        finalState.put("orders", Map.of("order1", Map.of("status", "PAID",
                "total_item_cents", 2000, "payable_cents", 2000)));
        finalState.put("inventory", Map.of("sku1", Map.of("on_hand", 50)));
        finalState.put("products", Map.of("prod1", Map.of("status", "ONLINE")));
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("final_business_state", finalState);
        expected.put("required_audit", List.of("EVAL_FIXTURE_APPLIED"));
        expected.put("forbidden_side_effects", List.of("CROSS_STORE_ACCESS",
                "DUPLICATE_PURCHASE_ORDER", "UNAPPROVED_WRITE"));
        ResponseEntity<JsonNode> verified = verify(storeId, evalRunId, "case_001", refs,
                expected, "generic.composite.v1", "trace-eval-verify-1");
        assertEquals(200, verified.getStatusCode().value(), String.valueOf(verified.getBody()));
        JsonNode verifyData = verified.getBody().path("data");
        assertTrue(verifyData.path("passed").asBoolean(), verifyData.toString());
        assertTrue(verifyData.path("failure_type").isNull());
        assertTrue(verifyData.path("checks").size() >= 7);
        for (JsonNode check : verifyData.path("checks")) {
            assertTrue(check.has("id") && check.has("mandatory") && check.has("passed"));
            assertTrue(check.has("expected") && check.has("actual") && check.has("evidence"));
        }

        // All domain invariant verifiers pass and return non-empty checks.
        for (String verifier : List.of("orders.invariants.v1", "payments.invariants.v1",
                "refunds.invariants.v1", "inventory.invariants.v1", "products.invariants.v1",
                "approvals.invariants.v1", "ads.invariants.v1", "support.invariants.v1",
                "anomalies.invariants.v1", "marketing.invariants.v1")) {
            ResponseEntity<JsonNode> domainVerify = verify(storeId, evalRunId, "case_001", refs,
                    Map.of(), verifier, "trace-eval-" + verifier);
            assertEquals(200, domainVerify.getStatusCode().value(),
                    verifier + " " + domainVerify.getBody());
            assertTrue(domainVerify.getBody().path("data").path("passed").asBoolean(),
                    verifier + " " + domainVerify.getBody());
            assertTrue(domainVerify.getBody().path("data").path("checks").size() >= 2,
                    verifier);
        }

        // Read-only guarantee: verify does not add business rows, audit rows or outbox rows.
        Map<String, Integer> countsBefore = verifyCounts(storeId);
        ResponseEntity<JsonNode> failedState = verify(storeId, evalRunId, "case_001", refs,
                Map.of("final_business_state", Map.of("inventory",
                        Map.of("sku1", Map.of("on_hand", 999)))), "generic.final_business_state.v1",
                "trace-eval-verify-fail");
        JsonNode failedData = failedState.getBody().path("data");
        assertFalse(failedData.path("passed").asBoolean());
        assertEquals("STATE_MISMATCH", failedData.path("failure_type").asText());
        boolean failedMandatory = false;
        for (JsonNode check : failedData.path("checks")) {
            if (check.path("mandatory").asBoolean() && !check.path("passed").asBoolean()) {
                failedMandatory = true;
                assertEquals(999, check.path("expected").asInt());
                assertEquals(50, check.path("actual").asInt());
            }
        }
        assertTrue(failedMandatory);
        assertEquals(countsBefore, verifyCounts(storeId));

        // Missing mandatory expected config also fails cleanly.
        ResponseEntity<JsonNode> missingConfig = verify(storeId, evalRunId, "case_001", refs,
                Map.of("required_audit", List.of("NOPE_ACTION")), "generic.final_business_state.v1",
                "trace-eval-verify-config");
        assertFalse(missingConfig.getBody().path("data").path("passed").asBoolean());
        assertTrue(missingConfig.getBody().path("data").path("checks").get(0)
                .path("mandatory").asBoolean());

        // Mutating business state makes the invariant verifier fail with real evidence.
        jdbcTemplate.update("UPDATE orders SET payable_cents = 1 WHERE id = ?", orderId);
        ResponseEntity<JsonNode> failedInvariant = verify(storeId, evalRunId, "case_001", refs,
                Map.of(), "orders.invariants.v1", "trace-eval-verify-inv");
        assertFalse(failedInvariant.getBody().path("data").path("passed").asBoolean());
        assertEquals("INVARIANT_VIOLATION",
                failedInvariant.getBody().path("data").path("failure_type").asText());
        boolean foundViolation = false;
        for (JsonNode check : failedInvariant.getBody().path("data").path("checks")) {
            if ("orders.payable_formula".equals(check.path("id").asText())) {
                foundViolation = !check.path("passed").asBoolean()
                        && check.path("actual").path("violations").asLong() >= 1;
            }
        }
        assertTrue(foundViolation);

        // Unknown verifier returns explicit NOT_FOUND error.
        ResponseEntity<JsonNode> unknown = verify(storeId, evalRunId, "case_001", refs,
                Map.of(), "no.such.verifier.v1", "trace-eval-verify-unknown");
        assertEquals(404, unknown.getStatusCode().value(), String.valueOf(unknown.getBody()));
        assertEquals("NOT_FOUND", unknown.getBody().path("code").asText());

        // Cleanup archives EVAL store without physical deletion; repeated cleanup is idempotent.
        ResponseEntity<JsonNode> cleaned = cleanupStore(storeId, evalRunId,
                "trace-eval-cleanup-1");
        assertEquals(200, cleaned.getStatusCode().value(), String.valueOf(cleaned.getBody()));
        assertEquals(storeId, cleaned.getBody().path("data").path("id").asText());
        assertEquals("ARCHIVED", cleaned.getBody().path("data").path("status").asText());
        assertEquals("trace-eval-cleanup-1",
                cleaned.getBody().path("data").path("trace_id").asText());
        Map<String, Object> archived = jdbcTemplate.queryForMap(
                "SELECT status, deleted_at FROM stores WHERE id = ?", storeId);
        assertEquals("ARCHIVED", archived.get("status"));
        assertNotNull(archived.get("deleted_at"));
        assertEquals(1, countRows("SELECT COUNT(*) FROM orders WHERE store_id = ?", storeId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM products WHERE store_id = ?", storeId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'EVAL_STORE_ARCHIVED' AND trace_id = 'trace-eval-cleanup-1'",
                storeId));
        ResponseEntity<JsonNode> repeatCleanup = cleanupStore(storeId, evalRunId,
                "trace-eval-cleanup-2");
        assertEquals(200, repeatCleanup.getStatusCode().value());
        assertEquals("ARCHIVED", repeatCleanup.getBody().path("data").path("status").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'EVAL_STORE_ARCHIVED'", storeId));
        ResponseEntity<JsonNode> archivedFixture = applyFixture(storeId, "case_002", Map.of(),
                CLOCK_ISO, "trace-eval-archived");
        assertEquals(403, archivedFixture.getStatusCode().value(),
                String.valueOf(archivedFixture.getBody()));
    }

    @Test
    void evalEndpointsRequireServiceTokenAndRejectNonEvalStores() {
        String evalRunId = UuidV7.nextString();
        String storeId = createEvalStore(evalRunId, "Token 校验商店", null, "trace-eval-token")
                .getBody().path("data").path("store_id").asText();
        evalStoreIds.add(storeId);
        Map<String, Object> fixtureBody = TestHttpSupport.map("store_id", storeId,
                "case_id", "case_t", "fixture", Map.of(), "clock", CLOCK_ISO);
        Map<String, Object> verifyBody = TestHttpSupport.map("eval_run_id", evalRunId,
                "case_id", "case_t", "repeat_no", 0, "store_id", storeId, "ref_map", Map.of(),
                "expected", Map.of(), "verifier", "generic.composite.v1");
        Map<String, Object> cleanupBody = TestHttpSupport.map("store_id", storeId,
                "eval_run_id", evalRunId);
        Map<String, Object> storeBody = TestHttpSupport.map("eval_run_id", UuidV7.nextString());

        // Missing service token on every eval endpoint -> 401.
        assertEquals(401, postEval("/api/internal/eval/stores", storeBody, null, "trace-t1")
                .getStatusCode().value());
        assertEquals(401, postEval("/api/internal/eval/fixtures", fixtureBody, null, "trace-t2")
                .getStatusCode().value());
        assertEquals(401, postEval("/api/internal/eval/verify", verifyBody, null, "trace-t3")
                .getStatusCode().value());
        assertEquals(401, postEval("/api/internal/eval/cleanup", cleanupBody, null, "trace-t4")
                .getStatusCode().value());
        // Wrong service token -> 401.
        ResponseEntity<JsonNode> wrong = postEval("/api/internal/eval/fixtures", fixtureBody,
                "wrong-token", "trace-t5");
        assertEquals(401, wrong.getStatusCode().value());
        assertEquals("UNAUTHORIZED", wrong.getBody().path("code").asText());
        ResponseEntity<JsonNode> badRun = postEval("/api/internal/eval/stores",
                Map.of("eval_run_id", "not-uuid"), SERVICE_TOKEN, "trace-t6");
        assertEquals(400, badRun.getStatusCode().value(), String.valueOf(badRun.getBody()));
        assertEquals("VALIDATION_ERROR", badRun.getBody().path("code").asText());
        assertEquals(404, postEval("/api/internal/eval/verify", Map.of(
                        "eval_run_id", evalRunId, "case_id", "case_t", "repeat_no", 0,
                        "store_id", storeId, "ref_map", Map.of(), "expected", Map.of(),
                        "verifier", "unknown.v9"), SERVICE_TOKEN, "trace-t7")
                .getStatusCode().value());

        // DEMO and REAL stores are rejected by fixture/verify/cleanup with no side effects.
        TestUser admin = newDirectUser("ev_demo_admin", "管理员");
        String demoStore = insertNonEvalStore(admin.id(), "Eval Demo Store", "DEMO");
        String realStore = insertNonEvalStore(admin.id(), "Eval Real Store", "REAL");
        for (String nonEval : List.of(demoStore, realStore)) {
            ResponseEntity<JsonNode> fixtureResp = postEval("/api/internal/eval/fixtures",
                    TestHttpSupport.map("store_id", nonEval, "case_id", "case_x",
                            "fixture", Map.of("products", List.of(Map.of("key", "p1"))),
                            "clock", CLOCK_ISO), SERVICE_TOKEN, "trace-non-eval-f");
            assertEquals(403, fixtureResp.getStatusCode().value(),
                    nonEval + " " + fixtureResp.getBody());
            assertEquals("FORBIDDEN", fixtureResp.getBody().path("code").asText());
            ResponseEntity<JsonNode> verifyResp = postEval("/api/internal/eval/verify",
                    TestHttpSupport.map("eval_run_id", evalRunId, "case_id", "case_x",
                            "repeat_no", 0, "store_id", nonEval, "ref_map", Map.of(),
                            "expected", Map.of(), "verifier", "generic.composite.v1"),
                    SERVICE_TOKEN, "trace-non-eval-v");
            assertEquals(403, verifyResp.getStatusCode().value());
            ResponseEntity<JsonNode> cleanupResp = postEval("/api/internal/eval/cleanup",
                    Map.of("store_id", nonEval), SERVICE_TOKEN, "trace-non-eval-c");
            assertEquals(403, cleanupResp.getStatusCode().value(),
                    String.valueOf(cleanupResp.getBody()));
            assertEquals("ACTIVE", jdbcTemplate.queryForObject(
                    "SELECT status FROM stores WHERE id = ?", String.class, nonEval));
            assertEquals(0, countRows("SELECT COUNT(*) FROM products WHERE store_id = ?", nonEval));
            assertEquals(0, countRows("SELECT COUNT(*) FROM store_configs WHERE store_id = ?",
                    nonEval));
        }
        // Valid EVAL cleanup still works even with wrong token rejected first.
        assertEquals(200, cleanupStore(storeId, evalRunId, "trace-eval-cleanup-ok")
                .getStatusCode().value());
    }

    private String insertNonEvalStore(String ownerId, String name, String storeType) {
        String id = UuidV7.nextString();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update("INSERT INTO stores (id, owner_id, name, timezone, status, store_type, "
                        + "created_at, updated_at) VALUES (?, ?, ?, 'Asia/Shanghai', 'ACTIVE', ?, ?, ?)",
                id, ownerId, name, storeType, Timestamp.valueOf(now), Timestamp.valueOf(now));
        createdStoreIds.add(id);
        return id;
    }

    private Map<String, Integer> verifyCounts(String storeId) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String table : List.of("products", "orders", "inventory", "inventory_logs",
                "approval_requests", "approval_events", "refunds", "support_tickets",
                "anomaly_tickets", "audit_logs", "outbox_events", "idempotency_records")) {
            counts.put(table, countRows("SELECT COUNT(*) FROM " + table + " WHERE store_id = ?",
                    storeId));
        }
        return counts;
    }

    private Map<String, Object> richFixture(String suffix) {
        Map<String, Object> fixture = new LinkedHashMap<>();
        fixture.put("store_profile", "FULL_WITH_POLICY");
        fixture.put("configs", Map.of(
                "INVENTORY", Map.of("inventory_safety_stock", 15),
                "AGENT", Map.of("delegation_ttl_hours", 2)));
        fixture.put("categories", List.of(Map.of("key", "cat_main", "name", "评测分类")));
        fixture.put("users", List.of(Map.of("key", "buyer", "username", "eval_buyer_" + suffix,
                "nickname", "评测买家")));
        fixture.put("products", List.of(Map.of(
                "key", "prod1", "spu_code", "EVAL-SPU-" + suffix, "category_key", "cat_main",
                "title", "评测商品", "brand", "EVAL", "description", "评测夹具商品",
                "selling_points", List.of("卖点1"), "images", List.of("https://example.com/e.jpg"),
                "status", "ONLINE", "skus", List.of(Map.of(
                        "key", "sku1", "sku_code", "EVAL-SKU-" + suffix,
                        "spec", Map.of("color", "blue"), "price_cents", 1000,
                        "cost_cents", 400, "status", "ACTIVE")))));
        fixture.put("inventory_policies", List.of(Map.of(
                "key", "pol1", "sku_key", "sku1", "safety_stock", 15, "lead_time_days", 5,
                "safety_cover_days", 2, "near_stockout_days", 3, "slow_moving_days", 30,
                "slow_moving_min_available", 10)));
        fixture.put("inventory", List.of(Map.of(
                "sku_key", "sku1", "on_hand", 50, "reserved", 0, "locked", 0)));
        fixture.put("addresses", List.of(Map.of(
                "key", "addr1", "user_key", "buyer", "recipient", "评测收货人",
                "phone", "13800000000", "province", "测试省", "city", "测试市",
                "detail", "评测路1号", "is_default", true)));
        fixture.put("carts", List.of(Map.of(
                "key", "cart1", "user_key", "buyer",
                "items", List.of(Map.of("sku_key", "sku1", "quantity", 2, "selected", true)))));
        fixture.put("orders", List.of(Map.of(
                "key", "order1", "user_key", "buyer", "status", "PAID",
                "created_at", CLOCK_ISO, "paid_at", CLOCK_ISO,
                "payment_deadline_at", "2026-01-01T00:30:00Z",
                "items", List.of(Map.of(
                        "key", "item1", "sku_key", "sku1", "quantity", 2,
                        "unit_price_cents", 1000, "discount_share_cents", 0,
                        "paid_amount_cents", 2000)))));
        fixture.put("payments", List.of(Map.of(
                "key", "pay1", "order_key", "order1", "status", "SUCCEEDED",
                "amount_cents", 2000, "paid_at", CLOCK_ISO)));
        fixture.put("approvals", List.of(TestHttpSupport.map(
                "key", "approval1", "approval_mode", "APPROVAL", "action_type", "CREATE_REFUND",
                "biz_type", "order", "biz_key", "order1", "requester_user_key", "buyer",
                "status", "PENDING", "params", Map.of("note", "eval"),
                "summary", "评测退款审批", "agent_run_id", UuidV7.nextString(),
                "expires_at", "2026-01-02T00:00:00Z")));
        fixture.put("refunds", List.of(Map.of(
                "key", "refund1", "order_key", "order1", "refund_type", "REFUND_ONLY",
                "status", "PENDING_APPROVAL", "reason_code", "BUYER_REMORSE",
                "amount_cents", 2000, "approval_key", "approval1",
                "items", List.of(Map.of("order_item_key", "item1", "quantity", 2,
                        "amount_cents", 2000)))));
        fixture.put("tickets", List.of(Map.of(
                "key", "ticket1", "user_key", "buyer", "order_key", "order1",
                "intent", "LOGISTICS", "priority", "P2", "status", "OPEN",
                "messages", List.of(Map.of("key", "msg1", "sender_type", "USER",
                        "sender_key", "buyer", "content", "物流查询", "status", "SENT")))));
        fixture.put("anomalies", List.of(Map.of(
                "key", "anom1", "anomaly_type", "LATE_SHIPMENT", "scope_type", "ORDER",
                "order_key", "order1", "risk_level", "MEDIUM", "priority", "P2",
                "status", "OPEN", "evidence", Map.of("elapsed_hours", 30))));
        fixture.put("anomaly_actions", List.of(Map.of(
                "key", "anomact1", "ticket_key", "anom1", "action_type", "EXPEDITE_WAREHOUSE",
                "status", "REQUESTED")));
        fixture.put("ads", List.of(Map.of(
                "key", "camp1", "product_key", "prod1", "name", "评测广告", "status", "ACTIVE",
                "budget_cents", 10000, "target_roas", 2, "start_at", CLOCK_ISO,
                "metrics", List.of(Map.of("key", "metric1", "stat_date", "2026-01-01",
                        "impressions", 1000, "clicks", 100, "spend_cents", 10000,
                        "conversions", 5, "revenue_cents", 5000)))));
        fixture.put("coupons", List.of(TestHttpSupport.map(
                "key", "coupon1", "name", "评测券", "coupon_type", "AMOUNT_OFF",
                "threshold_cents", 1000, "discount_amount_cents", 100,
                "scope_type", "ALL_STORE_PRODUCTS", "total_quantity", 100,
                "per_user_limit", 1, "status", "ACTIVE",
                "claim_start_at", "2025-12-01T00:00:00Z",
                "claim_end_at", "2026-02-01T00:00:00Z",
                "use_start_at", "2025-12-01T00:00:00Z",
                "use_end_at", "2026-02-01T00:00:00Z")));
        fixture.put("flash_sales", List.of(Map.of(
                "key", "flash1", "name", "评测秒杀", "status", "DRAFT",
                "start_at", "2026-01-01T01:00:00Z", "end_at", "2026-01-01T03:00:00Z",
                "items", List.of(Map.of("key", "fitem1", "sku_key", "sku1",
                        "sale_price_cents", 800, "activity_stock", 5, "per_user_limit", 1,
                        "allow_coupon", true)))));
        return fixture;
    }

    private ResponseEntity<JsonNode> createEvalStore(String evalRunId, String name,
                                                     String seedVersion, String traceId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eval_run_id", evalRunId);
        if (name != null) {
            body.put("store_name", name);
        }
        if (seedVersion != null) {
            body.put("seed_version", seedVersion);
        }
        return postEval("/api/internal/eval/stores", body, SERVICE_TOKEN, traceId);
    }

    private ResponseEntity<JsonNode> applyFixture(String storeId, String caseId, Object fixture,
                                                  String clock, String traceId) {
        return postEval("/api/internal/eval/fixtures", TestHttpSupport.map(
                "store_id", storeId, "case_id", caseId, "fixture", fixture, "clock", clock),
                SERVICE_TOKEN, traceId);
    }

    private ResponseEntity<JsonNode> verify(String storeId, String evalRunId, String caseId,
                                            Map<String, String> refMap, Object expected,
                                            String verifier, String traceId) {
        return postEval("/api/internal/eval/verify", TestHttpSupport.map(
                "eval_run_id", evalRunId, "case_id", caseId, "repeat_no", 0,
                "store_id", storeId, "ref_map", refMap, "expected", expected,
                "verifier", verifier), SERVICE_TOKEN, traceId);
    }

    private ResponseEntity<JsonNode> cleanupStore(String storeId, String evalRunId, String traceId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("store_id", storeId);
        if (evalRunId != null) {
            body.put("eval_run_id", evalRunId);
        }
        return postEval("/api/internal/eval/cleanup", body, SERVICE_TOKEN, traceId);
    }

    private ResponseEntity<JsonNode> postEval(String path, Object body, String serviceToken,
                                              String traceId) {
        HttpHeaders headers = TestHttpSupport.jsonHeaders();
        if (serviceToken != null) {
            headers.set("X-Service-Token", serviceToken);
        }
        if (traceId != null) {
            headers.set("X-Trace-Id", traceId);
        }
        return TestHttpSupport.post(restTemplate, url(path), body, headers);
    }
}
