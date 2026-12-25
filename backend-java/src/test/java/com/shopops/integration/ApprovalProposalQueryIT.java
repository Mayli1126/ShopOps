package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.json.JsonCanonicalizer;
import com.shopops.common.security.StoreAccessInterceptor;
import com.shopops.support.ApprovalTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApprovalProposalQueryIT extends ApprovalTestBase {

    @Test
    void actionCatalogIsTypedAndAllowsOnlyActiveStoreMembers() {
        TestUser admin = newDirectUser("cat_admin", "管理员");
        String store = newStore(admin, "Catalog Store");
        TestUser ops = newMember(store, "cat_ops", "OPS", "运营");
        TestUser cs = newMember(store, "cat_cs", "CS", "客服");
        TestUser nonMember = newDirectUser("cat_outsider", "外部");
        TestUser platformAdmin = newPlatformAdmin();

        ResponseEntity<JsonNode> opsCatalog = getCatalog(store, ops);
        assertEquals(200, opsCatalog.getStatusCode().value(), String.valueOf(opsCatalog.getBody()));
        JsonNode data = opsCatalog.getBody().path("data");
        assertEquals(29, data.path("actions").size());
        assertFalse(data.path("direct_actions").isEmpty());

        JsonNode publish = findAction(data, "PUBLISH_PRODUCT");
        assertEquals("APPROVAL", publish.path("mode").asText());
        assertEquals("HIGH", publish.path("risk_level").asText());
        assertTrue(publish.path("executor_available").asBoolean());
        assertTrue(publish.path("required_roles").toString().contains("OPS"));
        assertTrue(publish.path("params_schema").has("properties"));
        assertTrue(publish.path("pending_object_state").has("pre_pose")
                || publish.path("pending_object_state").has("prepose"));

        JsonNode adjust = findAction(data, "ADJUST_INVENTORY");
        assertEquals("APPROVAL", adjust.path("mode").asText());
        assertFalse(adjust.path("executor_available").asBoolean());

        JsonNode risk = findAction(data, "MARK_ORDER_RISK");
        assertEquals("CONFIRMATION", risk.path("mode").asText());
        assertEquals("MEDIUM", risk.path("risk_level").asText());
        assertTrue(risk.path("executor_available").asBoolean());

        assertEquals(200, getCatalog(store, cs).getStatusCode().value());
        assertEquals(403, getCatalog(store, nonMember).getStatusCode().value());
        assertEquals(403, getCatalog(store, platformAdmin).getStatusCode().value());
        assertEquals(401, TestHttpSupport.get(restTemplate, url("/api/ops/actions/catalog"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, store))
                .getStatusCode().value());
    }

    @Test
    void proposalWithoutExecutorReturns501AndCreatesNoApprovalOrPending() {
        TestUser admin = newDirectUser("noexec_admin", "管理员");
        String store = newStore(admin, "No Executor Store");
        TestUser ops = newMember(store, "noexec_ops", "OPS", "运营");
        String key = "noexec-key-12345";
        ResponseEntity<JsonNode> response = propose(store, ops, key, "ADJUST_INVENTORY", "APPROVAL",
                TestHttpSupport.map("sku_id", UuidV7.nextString(), "delta", -1, "reason", "test"),
                "调整库存", null);
        assertEquals(501, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertEquals("NOT_IMPLEMENTED", response.getBody().path("code").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM approval_requests WHERE store_id = ?", store));
        assertEquals(0, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? "
                + "AND anomaly_type = 'T11_MOCK'", store));
        assertEquals(0, count("SELECT COUNT(*) FROM idempotency_records WHERE `key` = ?", key));
    }

    @Test
    void proposalValidationFieldsAuditAndSanitization() {
        TestUser admin = newDirectUser("prop_admin", "管理员");
        String store = newStore(admin, "Proposal Store");
        TestUser ops = newMember(store, "prop_ops", "OPS", "运营小王");
        TestUser cs = newMember(store, "prop_cs", "CS", "客服");
        String productId = UuidV7.nextString();
        String key = "prop-key-00001";

        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("phone", "13800138000");
        evidence.put("token", "secret-token-value");
        evidence.put("address", "科技园路1号");
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("email", "alice@example.com");
        nested.put("amount_cents", 1999);
        evidence.put("nested", nested);

        ResponseEntity<JsonNode> response = propose(store, ops, key, "PUBLISH_PRODUCT",
                "APPROVAL", TestHttpSupport.map("product_id", productId),
                "发布商品 13800138000", evidence);
        assertEquals(202, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode data = response.getBody().path("data");
        String approvalId = data.path("approval_id").asText();
        assertEquals("PENDING", data.path("status").asText());
        assertEquals("APPROVAL", data.path("approval_mode").asText());
        assertEquals("发布商品 138****8000", data.path("summary").asText());

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT * FROM approval_requests WHERE id = ?", approvalId);
        assertEquals(store, row.get("store_id"));
        assertEquals("APPROVAL", row.get("approval_mode"));
        assertEquals("PUBLISH_PRODUCT", row.get("action_type"));
        assertEquals("product", row.get("biz_type"));
        assertEquals(productId, row.get("biz_id"));
        assertEquals(0L, ((Number) row.get("expected_biz_version")).longValue());
        assertEquals("PENDING", row.get("status"));
        assertEquals("HIGH", row.get("risk_level"));
        assertEquals(0, ((Number) row.get("execution_attempts")).intValue());
        assertEquals(0L, ((Number) row.get("version")).longValue());
        assertNull(row.get("consumed_at"));
        assertNull(row.get("executed_at"));
        String paramsJson = String.valueOf(row.get("params_json"));
        JsonNode paramsNode = JsonCanonicalizer.readStrict(paramsJson);
        assertEquals(productId, paramsNode.path("product_id").asText());
        assertEquals(1, paramsNode.path("version_no").asInt());
        assertEquals(0, paramsNode.path("expected_version").asInt());
        String expectedHash = JsonCanonicalizer.sha256Hex(paramsNode);
        assertEquals(expectedHash, row.get("params_hash"));
        assertTrue(expectedHash.matches("^[0-9a-f]{64}$"));
        String requestKey = String.valueOf(row.get("request_key"));
        assertTrue(requestKey.matches("^approval:[0-9a-f]{64}$"));
        assertEquals(73, requestKey.length());
        Long expirySeconds = jdbcTemplate.queryForObject(
                "SELECT TIMESTAMPDIFF(SECOND, created_at, expires_at) FROM approval_requests WHERE id = ?",
                Long.class, approvalId);
        assertEquals(24L * 3600L, expirySeconds);
        assertEquals(ops.id(), row.get("requester_user_id"));
        Map<String, Object> pending = pending(store, productId);
        assertEquals("PENDING_REVIEW", pending.get("state"));
        assertEquals(0L, ((Number) pending.get("version")).longValue());

        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'CREATED' AND actor_id = ?", approvalId, ops.id()));
        Map<String, Object> audit = jdbcTemplate.queryForMap(
                "SELECT action, approval_id, after_json FROM audit_logs WHERE biz_type = 'APPROVAL' "
                        + "AND biz_id = ? AND action = 'APPROVAL_CREATED'", approvalId);
        assertEquals(approvalId, audit.get("approval_id"));
        String auditText = String.valueOf(audit.get("after_json"));
        assertFalse(auditText.contains("13800138000"));
        assertFalse(auditText.contains("secret-token-value"));
        assertTrue(auditText.contains("138****8000"));

        ResponseEntity<JsonNode> detail = getApproval(store, cs, approvalId);
        assertEquals(200, detail.getStatusCode().value());
        JsonNode detailData = detail.getBody().path("data");
        assertEquals("运营小王", detailData.path("requester_name").asText());
        assertFalse(detailData.has("events"));
        JsonNode sanitizedEvidence = detailData.path("evidence_json");
        assertEquals("138****8000", sanitizedEvidence.path("phone").asText());
        assertEquals("***", sanitizedEvidence.path("token").asText());
        assertEquals("***", sanitizedEvidence.path("address").asText());
        assertEquals("a***@example.com", sanitizedEvidence.path("nested").path("email").asText());
        assertEquals(1999, sanitizedEvidence.path("nested").path("amount_cents").asInt());
        assertEquals("发布商品 138****8000", detailData.path("summary").asText());
        assertEquals("发布商品 138****8000", jdbcTemplate.queryForObject(
                "SELECT comment FROM approval_events WHERE approval_id = ? AND event_type='CREATED'",
                String.class, approvalId));
        assertFalse(String.valueOf(row.get("evidence_json")).isEmpty());

        // mode mismatch and role/action validation
        String product2 = UuidV7.nextString();
        ResponseEntity<JsonNode> modeMismatch = propose(store, ops, "mode-key-00001", "PUBLISH_PRODUCT",
                "CONFIRMATION", TestHttpSupport.map("product_id", product2), null, null);
        assertEquals(409, modeMismatch.getStatusCode().value());
        assertEquals("APPROVAL_REQUIRED", modeMismatch.getBody().path("code").asText());
        ResponseEntity<JsonNode> confirmMismatch = propose(store, ops, "mode-key-00002",
                "MARK_ORDER_RISK", "APPROVAL",
                TestHttpSupport.map("order_id", UuidV7.nextString(), "risk_level", "HIGH", "reason", "r"),
                null, null);
        assertEquals(409, confirmMismatch.getStatusCode().value());
        assertEquals("CONFIRMATION_REQUIRED", confirmMismatch.getBody().path("code").asText());
        ResponseEntity<JsonNode> forbidden = propose(store, cs, "role-key-00001", "PUBLISH_PRODUCT",
                "APPROVAL", TestHttpSupport.map("product_id", UuidV7.nextString()), null, null);
        assertEquals(403, forbidden.getStatusCode().value());
        assertEquals("FORBIDDEN", forbidden.getBody().path("code").asText());
        ResponseEntity<JsonNode> unknown = propose(store, ops, "unknown-key-0001", "NO_SUCH_ACTION",
                "APPROVAL", TestHttpSupport.map(), null, null);
        assertEquals(404, unknown.getStatusCode().value());
        assertEquals("NOT_FOUND", unknown.getBody().path("code").asText());
        ResponseEntity<JsonNode> badUuid = propose(store, ops, "uuid-key-00001", "PUBLISH_PRODUCT",
                "APPROVAL", TestHttpSupport.map("product_id", "not-a-uuid"), null, null);
        assertEquals(400, badUuid.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", badUuid.getBody().path("code").asText());
        assertTrue(badUuid.getBody().path("details").path("field").asText().contains("product_id"));
        ResponseEntity<JsonNode> systemField = propose(store, ops, "sys-key-000001", "PUBLISH_PRODUCT",
                "APPROVAL", TestHttpSupport.map("product_id", UuidV7.nextString(), "store_id", store),
                null, null);
        assertEquals(400, systemField.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", systemField.getBody().path("code").asText());
        ResponseEntity<JsonNode> badSummary = propose(store, ops, "sum-key-000001", "PUBLISH_PRODUCT",
                "APPROVAL", TestHttpSupport.map("product_id", UuidV7.nextString()), "x".repeat(513), null);
        assertEquals(400, badSummary.getStatusCode().value());

        // caller-supplied injected fields are overwritten/recomputed server-side
        String product3 = UuidV7.nextString();
        Map<String, Object> staleParams = TestHttpSupport.map("product_id", product3,
                "version_no", 99, "expected_version", 99);
        ResponseEntity<JsonNode> overwritten = propose(store, ops, "inj-key-000001", "PUBLISH_PRODUCT",
                "APPROVAL", staleParams, "覆盖注入", null);
        assertEquals(202, overwritten.getStatusCode().value(), String.valueOf(overwritten.getBody()));
        String overwrittenId = overwritten.getBody().path("data").path("approval_id").asText();
        JsonNode effective = JsonCanonicalizer.readStrict(String.valueOf(jdbcTemplate.queryForObject(
                "SELECT params_json FROM approval_requests WHERE id = ?", String.class, overwrittenId)));
        assertEquals(0, effective.path("expected_version").asInt());
        assertEquals(1, effective.path("version_no").asInt());
    }

    @Test
    void proposalIdempotencyReplayAndConflict() {
        TestUser admin = newDirectUser("idem_admin", "管理员");
        String store = newStore(admin, "Idem Store");
        TestUser ops = newMember(store, "idem_ops", "OPS", "运营");
        String productId = UuidV7.nextString();
        String key = "idem-key-000001";
        ResponseEntity<JsonNode> first = propose(store, ops, key, "PUBLISH_PRODUCT", "APPROVAL",
                TestHttpSupport.map("product_id", productId), "首次", null);
        assertEquals(202, first.getStatusCode().value());
        String approvalId = first.getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> replay = propose(store, ops, key, "PUBLISH_PRODUCT", "APPROVAL",
                TestHttpSupport.map("product_id", productId), "首次", null);
        assertEquals(202, replay.getStatusCode().value());
        assertEquals(approvalId, replay.getBody().path("data").path("approval_id").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM approval_requests WHERE store_id = ?", store));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ?", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE approval_id = ? AND action = 'APPROVAL_CREATED'",
                approvalId));

        ResponseEntity<JsonNode> conflict = propose(store, ops, key, "PUBLISH_PRODUCT", "APPROVAL",
                TestHttpSupport.map("product_id", productId), "不同摘要", null);
        assertEquals(409, conflict.getStatusCode().value());
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.getBody().path("code").asText());
    }

    @Test
    void listDetailEventsPaginationFiltersDisplayNamesAndCrossStoreIsolation() {
        TestUser admin = newDirectUser("list_admin", "管理员");
        String storeA = newStore(admin, "List Store A");
        String storeB = newStore(admin, "List Store B");
        TestUser opsA = newMember(storeA, "list_ops_a", "OPS", "运营小王");
        TestUser opsNoNick = newMember(storeA, "list_ops_nonick", "OPS", "");
        TestUser approverA = newMember(storeA, "list_appr_a", "APPROVER", "审批人老李");
        TestUser csA = newMember(storeA, "list_cs_a", "CS", "客服");
        TestUser opsB = newMember(storeB, "list_ops_b", "OPS", "B运营");

        String p1 = UuidV7.nextString();
        String p2 = UuidV7.nextString();
        String p3 = UuidV7.nextString();
        String pOther = UuidV7.nextString();
        String a1 = approvalId(publishProposal(storeA, opsA, p1, "list-key-000001"));
        String a2 = approvalId(publishProposal(storeA, opsNoNick, p2, "list-key-000002"));
        String a3 = approvalId(riskProposal(storeA, opsA, p3, "list-key-000003"));
        String aOther = approvalId(riskProposal(storeB, opsB, pOther, "list-key-000004"));

        LocalDateTime base = LocalDateTime.now(ZoneOffset.UTC).minusMinutes(10);
        jdbcTemplate.update("UPDATE approval_requests SET created_at = ? WHERE id = ?",
                Timestamp.valueOf(base), a1);
        jdbcTemplate.update("UPDATE approval_requests SET created_at = ? WHERE id = ?",
                Timestamp.valueOf(base.plusMinutes(1)), a2);
        jdbcTemplate.update("UPDATE approval_requests SET created_at = ? WHERE id = ?",
                Timestamp.valueOf(base.plusMinutes(2)), a3);

        ResponseEntity<JsonNode> defaultList = listApprovals(storeA, csA, "");
        assertEquals(200, defaultList.getStatusCode().value(), String.valueOf(defaultList.getBody()));
        JsonNode page = defaultList.getBody().path("data");
        assertEquals(3, page.path("total").asInt());
        assertEquals(1, page.path("page").asInt());
        assertEquals(20, page.path("page_size").asInt());
        assertEquals(a3, page.path("items").get(0).path("id").asText());
        assertEquals(a2, page.path("items").get(1).path("id").asText());
        assertEquals(a1, page.path("items").get(2).path("id").asText());
        assertEquals("运营小王", page.path("items").get(2).path("requester_name").asText());
        assertEquals(opsNoNick.username(), page.path("items").get(1).path("requester_name").asText());

        ResponseEntity<JsonNode> filtered = listApprovals(storeA, opsA,
                "?status=PENDING&mode=APPROVAL&biz_type=product&page=1&page_size=1&sort=created_at");
        assertEquals(200, filtered.getStatusCode().value(), String.valueOf(filtered.getBody()));
        JsonNode filteredPage = filtered.getBody().path("data");
        assertEquals(2, filteredPage.path("total").asInt());
        assertEquals(1, filteredPage.path("items").size());
        assertEquals(a1, filteredPage.path("items").get(0).path("id").asText());

        ResponseEntity<JsonNode> page2 = listApprovals(storeA, opsA,
                "?page=2&page_size=2&sort=created_at");
        assertEquals(200, page2.getStatusCode().value());
        assertEquals(1, page2.getBody().path("data").path("items").size());
        assertEquals(a3, page2.getBody().path("data").path("items").get(0).path("id").asText());

        assertEquals(400, listApprovals(storeA, opsA, "?status=UNKNOWN").getStatusCode().value());
        assertEquals(400, listApprovals(storeA, opsA, "?mode=BAD").getStatusCode().value());
        assertEquals(400, listApprovals(storeA, opsA, "?biz_type=bad").getStatusCode().value());
        assertEquals(400, listApprovals(storeA, opsA, "?page=0").getStatusCode().value());
        assertEquals(400, listApprovals(storeA, opsA, "?page_size=101").getStatusCode().value());
        assertEquals(400, listApprovals(storeA, opsA, "?sort=updated_at").getStatusCode().value());

        ResponseEntity<JsonNode> approveResponse = approve(storeA, approverA, a1, "list-appr-key-1", "同意");
        assertEquals(200, approveResponse.getStatusCode().value(), String.valueOf(approveResponse.getBody()));
        JsonNode detail = getApproval(storeA, csA, a1).getBody().path("data");
        assertEquals("审批人老李", detail.path("decided_by_name").asText());
        assertEquals("EXECUTED", detail.path("status").asText());
        assertNotNull(detail.path("consumed_at").asText());
        assertFalse(detail.has("events"));

        ResponseEntity<JsonNode> evPage = listEvents(storeA, csA, a1, "?page=1&page_size=2");
        assertEquals(200, evPage.getStatusCode().value(), String.valueOf(evPage.getBody()));
        JsonNode events = evPage.getBody().path("data");
        assertTrue(events.path("total").asInt() >= 3);
        assertEquals(2, events.path("items").size());
        assertEquals("CREATED", events.path("items").get(0).path("event_type").asText());
        assertEquals("运营小王", events.path("items").get(0).path("actor_name").asText());
        assertEquals("APPROVED", events.path("items").get(1).path("event_type").asText());
        assertEquals("审批人老李", events.path("items").get(1).path("actor_name").asText());
        ResponseEntity<JsonNode> evPage2 = listEvents(storeA, csA, a1, "?page=2&page_size=2");
        JsonNode second = evPage2.getBody().path("data").path("items");
        assertEquals("EXECUTED", second.get(0).path("event_type").asText());
        assertTrue(second.get(0).path("actor_name").isNull());

        // store isolation and cross-store audit
        assertEquals(1, listApprovals(storeB, opsB, "").getBody().path("data").path("total").asInt());
        ResponseEntity<JsonNode> crossStore = getApproval(storeA, admin, aOther);
        assertEquals(403, crossStore.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", crossStore.getBody().path("code").asText());
        assertTrue(count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'APPROVAL_CROSS_STORE_ACCESS'", storeB) >= 1);
        assertEquals(404, getApproval(storeA, opsA, UuidV7.nextString()).getStatusCode().value());
        assertEquals(404, getApproval(storeA, opsA, "not-a-uuid").getStatusCode().value());
        TestUser outsider = newDirectUser("list_outsider", "外部");
        assertEquals(403, getApproval(storeA, outsider, a1).getStatusCode().value());
        TestUser platformAdmin = newPlatformAdmin();
        assertEquals(403, listApprovals(storeA, platformAdmin, "").getStatusCode().value());
        assertEquals(403, listEvents(storeA, outsider, a1, "").getStatusCode().value());
    }

    private JsonNode findAction(JsonNode data, String actionType) {
        for (JsonNode action : data.path("actions")) {
            if (actionType.equals(action.path("action_type").asText())) {
                return action;
            }
        }
        throw new AssertionError("Missing action in catalog: " + actionType);
    }
}
