package com.shopops.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.approval.service.ApprovalExecutionDispatcher;
import com.shopops.approval.service.ApprovalExpiryService;
import com.shopops.common.id.UuidV7;
import com.shopops.common.security.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Shared T11 integration helpers: direct users/stores, mock pending objects, HTTP calls, cleanup. */
public abstract class ApprovalTestBase extends AuthTestBase {
    @Autowired
    protected JwtService jwtService;

    @Autowired
    protected MockActionTestControl mockControl;

    @Autowired
    protected ApprovalExecutionDispatcher executionDispatcher;

    @Autowired
    protected ApprovalExpiryService expiryService;

    protected final List<String> createdStoreIds = new ArrayList<>();
    protected final List<String> createdUserIds = new ArrayList<>();

    @BeforeEach
    void setUpApprovalFixture() {
        mockControl.reset();
    }

    @AfterEach
    void cleanApprovalFixture() {
        for (String storeId : createdStoreIds) {
            jdbcTemplate.update("DELETE FROM anomaly_actions WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM anomaly_tickets WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM approval_events WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM approval_requests WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM outbox_events WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store_configs WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store_members WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM stores WHERE id = ?", storeId);
        }
        for (String userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM auth_sessions WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
        jdbcTemplate.update("DELETE FROM audit_logs");
        jdbcTemplate.update("DELETE FROM idempotency_records");
        jdbcTemplate.update("DELETE FROM processed_events");
        createdStoreIds.clear();
        createdUserIds.clear();
    }

    protected TestUser newDirectUser(String prefix, String nickname) {
        String id = UuidV7.nextString();
        String username = TestHttpSupport.uniqueUsername(prefix);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO users (id, username, password_hash, nickname, status, platform_role, "
                        + "created_at, updated_at) VALUES (?, ?, 'direct-test-hash', ?, 'ACTIVE', 'NONE', ?, ?)",
                id, username, nickname, Timestamp.valueOf(now), Timestamp.valueOf(now));
        createdUserIds.add(id);
        return new TestUser(id, username, jwtService.issueAccessToken(id, "NONE"));
    }

    protected TestUser newPlatformAdmin() {
        String id = UuidV7.nextString();
        String username = TestHttpSupport.uniqueUsername("platform_t11");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO users (id, username, password_hash, nickname, status, platform_role, "
                        + "created_at, updated_at) VALUES (?, ?, 'direct-test-hash', '平台管理员', 'ACTIVE', "
                        + "'PLATFORM_ADMIN', ?, ?)",
                id, username, Timestamp.valueOf(now), Timestamp.valueOf(now));
        createdUserIds.add(id);
        return new TestUser(id, username, jwtService.issueAccessToken(id, "PLATFORM_ADMIN"));
    }

    protected String newStore(TestUser owner, String name) {
        String id = UuidV7.nextString();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO stores (id, owner_id, name, timezone, status, store_type, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 'Asia/Shanghai', 'ACTIVE', 'REAL', ?, ?)",
                id, owner.id(), name, Timestamp.valueOf(now), Timestamp.valueOf(now));
        createdStoreIds.add(id);
        insertMember(id, owner.id(), "STORE_ADMIN", now);
        return id;
    }

    protected TestUser newMember(String storeId, String prefix, String role, String nickname) {
        TestUser user = newDirectUser(prefix, nickname);
        insertMember(storeId, user.id(), role, LocalDateTime.now(ZoneOffset.UTC));
        return user;
    }

    private void insertMember(String storeId, String userId, String role, LocalDateTime now) {
        jdbcTemplate.update(
                "INSERT INTO store_members (id, store_id, user_id, role, status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)",
                UuidV7.nextString(), storeId, userId, role, Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    protected void setApprovalConfig(String storeId, int expiryHours, int maxRetries,
                                     String backoffJson) {
        String json = "{\"approval_expiry_hours\":" + expiryHours
                + ",\"approval_execution_max_retries\":" + maxRetries
                + ",\"approval_execution_backoff_seconds\":" + backoffJson + "}";
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO store_configs (id, store_id, config_type, config_json, version, updated_by, "
                        + "created_at, updated_at) VALUES (?, ?, 'APPROVAL', ?, 0, NULL, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE config_json = VALUES(config_json), updated_at = VALUES(updated_at)",
                UuidV7.nextString(), storeId, json, Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    protected void createPendingObject(String storeId, String objectId, String bizType,
                                       String state, long version) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String evidence = "{\"state\":\"" + state + "\",\"biz_type\":\"" + bizType + "\"}";
        jdbcTemplate.update(
                "INSERT INTO anomaly_tickets (id, store_id, anomaly_type, scope_type, scope_id, "
                        + "order_id, risk_level, priority, status, active_key, evidence_json, plan_json, "
                        + "first_detected_at, last_detected_at, version, created_at, updated_at) "
                        + "VALUES (?, ?, 'T11_MOCK', 'STORE', ?, NULL, 'LOW', 'P3', 'OPEN', NULL, ?, NULL, "
                        + "?, ?, ?, ?, ?)",
                objectId, storeId, storeId, evidence, Timestamp.valueOf(now), Timestamp.valueOf(now),
                version, Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    protected HttpHeaders opsHeaders(TestUser user, String storeId) {
        return TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, storeId);
    }

    protected ResponseEntity<JsonNode> propose(String storeId, TestUser user, String key, String actionType,
                                               String mode, Map<String, Object> params, String summary,
                                               Map<String, Object> evidence) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action_type", actionType);
        body.put("approval_mode", mode);
        body.put("params", params);
        if (summary != null) {
            body.put("summary", summary);
        }
        if (evidence != null) {
            body.put("evidence", evidence);
        }
        return proposeRaw(storeId, user, key, body);
    }

    protected ResponseEntity<JsonNode> proposeRaw(String storeId, TestUser user, String key, Object body) {
        HttpHeaders headers = opsHeaders(user, storeId);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return TestHttpSupport.post(restTemplate, url("/api/ops/actions"), body, headers);
    }

    protected ResponseEntity<JsonNode> publishProposal(String storeId, TestUser user, String productId,
                                                       String key) {
        return propose(storeId, user, key, "PUBLISH_PRODUCT", "APPROVAL",
                TestHttpSupport.map("product_id", productId), "发布商品", null);
    }

    protected ResponseEntity<JsonNode> riskProposal(String storeId, TestUser user, String orderId,
                                                    String key) {
        return propose(storeId, user, key, "MARK_ORDER_RISK", "CONFIRMATION",
                TestHttpSupport.map("order_id", orderId, "risk_level", "HIGH", "reason", "异常订单"),
                "标记风险", null);
    }

    protected ResponseEntity<JsonNode> approve(String storeId, TestUser user, String approvalId,
                                               String key, String comment) {
        Map<String, Object> body = comment == null ? null : TestHttpSupport.map("comment", comment);
        return decision("approve", storeId, user, approvalId, key, body);
    }

    protected ResponseEntity<JsonNode> confirm(String storeId, TestUser user, String approvalId,
                                               String key, String comment) {
        Map<String, Object> body = comment == null ? null : TestHttpSupport.map("comment", comment);
        return decision("confirm", storeId, user, approvalId, key, body);
    }

    protected ResponseEntity<JsonNode> reject(String storeId, TestUser user, String approvalId,
                                              String key, String reason) {
        return decision("reject", storeId, user, approvalId, key,
                reason == null ? null : TestHttpSupport.map("reason", reason));
    }

    protected ResponseEntity<JsonNode> requestRevision(String storeId, TestUser user, String approvalId,
                                                       String key, String reason) {
        return decision("request-revision", storeId, user, approvalId, key,
                reason == null ? null : TestHttpSupport.map("reason", reason));
    }

    protected ResponseEntity<JsonNode> cancel(String storeId, TestUser user, String approvalId,
                                              String key, String reason) {
        Map<String, Object> body = reason == null ? null : TestHttpSupport.map("reason", reason);
        return decision("cancel", storeId, user, approvalId, key, body);
    }

    private ResponseEntity<JsonNode> decision(String path, String storeId, TestUser user,
                                              String approvalId, String key, Object body) {
        HttpHeaders headers = opsHeaders(user, storeId);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return TestHttpSupport.post(restTemplate, url("/api/ops/approvals/" + approvalId + "/" + path),
                body, headers);
    }

    protected ResponseEntity<JsonNode> getApproval(String storeId, TestUser user, String approvalId) {
        return TestHttpSupport.get(restTemplate, url("/api/ops/approvals/" + approvalId),
                opsHeaders(user, storeId));
    }

    protected ResponseEntity<JsonNode> listApprovals(String storeId, TestUser user, String query) {
        return TestHttpSupport.get(restTemplate, url("/api/ops/approvals" + (query == null ? "" : query)),
                opsHeaders(user, storeId));
    }

    protected ResponseEntity<JsonNode> listEvents(String storeId, TestUser user, String approvalId,
                                                  String query) {
        return TestHttpSupport.get(restTemplate,
                url("/api/ops/approvals/" + approvalId + "/events" + (query == null ? "" : query)),
                opsHeaders(user, storeId));
    }

    protected ResponseEntity<JsonNode> getCatalog(String storeId, TestUser user) {
        return TestHttpSupport.get(restTemplate, url("/api/ops/actions/catalog"),
                opsHeaders(user, storeId));
    }

    protected String approvalId(ResponseEntity<JsonNode> response) {
        assertEquals(202, response.getStatusCode().value(), String.valueOf(response.getBody()));
        String id = response.getBody().path("data").path("approval_id").asText();
        assertNotNull(id);
        return id;
    }

    protected Map<String, Object> pending(String storeId, String objectId) {
        return jdbcTemplate.queryForMap(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(evidence_json, '$.state')) AS state, version "
                        + "FROM anomaly_tickets WHERE id = ? AND store_id = ? AND anomaly_type = 'T11_MOCK'",
                objectId, storeId);
    }

    protected int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    protected record TestUser(String id, String username, String token) {
    }
}
