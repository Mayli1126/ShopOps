package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.security.JwtService;
import com.shopops.support.ApprovalTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InternalDelegationIT extends ApprovalTestBase {

    @Autowired
    private JwtService jwtService;

    @Test
    void issuesRunScopedDelegationTokenWithConfigTtlAndEnforcesMembership() {
        TestUser admin = newDirectUser("del_admin", "管理员");
        String store = newStore(admin, "Delegation Store");
        TestUser ops = newMember(store, "del_ops", "OPS", "运营");
        TestUser outsider = newDirectUser("del_out", "外部用户");
        String runId = UuidV7.nextString();

        ResponseEntity<JsonNode> response = delegate(admin.token(), store, runId,
                "test-service-token");
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode data = response.getBody().path("data");
        assertEquals("Bearer", data.path("token_type").asText());
        assertEquals("agent:tools", data.path("scope").asText());
        assertTrue(data.path("expires_at").isTextual());
        String token = data.path("delegation_token").asText();
        assertFalse(token.isBlank());

        JsonNode header = TestHttpSupport.decodeJwtPart(token, 0);
        JsonNode payload = TestHttpSupport.decodeJwtPart(token, 1);
        assertEquals("RS256", header.path("alg").asText());
        assertEquals("delegation", payload.path("token_type").asText());
        assertEquals("agent:tools", payload.path("scope").asText());
        assertEquals(admin.id(), payload.path("sub").asText());
        assertEquals(store, payload.path("store_id").asText());
        assertEquals(runId, payload.path("run_id").asText());
        assertTrue(payload.path("jti").isTextual() && !payload.path("jti").asText().isBlank());
        long ttl = payload.path("exp").asLong() - payload.path("iat").asLong();
        assertEquals(48 * 3600L, ttl);

        // Delegation token must not be written to audit logs.
        Integer leaked = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE after_json LIKE ? OR before_json LIKE ?",
                Integer.class, "%" + token + "%", "%" + token + "%");
        assertEquals(0, leaked);
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE action = 'DELEGATION_ISSUED' "
                + "AND store_id = ? AND run_id = ?", store, runId));

        // AGENT config delegation_ttl_hours overrides default.
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update("INSERT INTO store_configs (id, store_id, config_type, config_json, "
                        + "version, updated_by, created_at, updated_at) VALUES (?, ?, 'AGENT', ?, 0, NULL, ?, ?)",
                UuidV7.nextString(), store, "{\"delegation_ttl_hours\":2}",
                Timestamp.valueOf(now), Timestamp.valueOf(now));
        ResponseEntity<JsonNode> custom = delegate(admin.token(), store, UuidV7.nextString(),
                "test-service-token");
        assertEquals(200, custom.getStatusCode().value(), String.valueOf(custom.getBody()));
        JsonNode customPayload = TestHttpSupport.decodeJwtPart(
                custom.getBody().path("data").path("delegation_token").asText(), 1);
        assertEquals(7200L, customPayload.path("exp").asLong()
                - customPayload.path("iat").asLong());

        // Service token is required and constant-time checked.
        ResponseEntity<JsonNode> noServiceToken = delegate(admin.token(), store, runId, null);
        assertEquals(401, noServiceToken.getStatusCode().value());
        assertEquals("UNAUTHORIZED", noServiceToken.getBody().path("code").asText());
        ResponseEntity<JsonNode> wrongServiceToken = delegate(admin.token(), store, runId, "wrong");
        assertEquals(401, wrongServiceToken.getStatusCode().value());

        // User JWT is required.
        ResponseEntity<JsonNode> noUserJwt = delegate(null, store, runId, "test-service-token");
        assertEquals(401, noUserJwt.getStatusCode().value());

        // Non-active member rejected without issuing token.
        ResponseEntity<JsonNode> denied = delegate(outsider.token(), store, runId,
                "test-service-token");
        assertEquals(403, denied.getStatusCode().value(), String.valueOf(denied.getBody()));
        assertEquals("FORBIDDEN", denied.getBody().path("code").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE action = 'DELEGATION_DENIED' "
                + "AND store_id = ? AND actor_id = ?", store, outsider.id()));

        // Invalid UUID body rejected.
        ResponseEntity<JsonNode> badBody = delegate(admin.token(), "not-a-uuid", runId,
                "test-service-token");
        assertEquals(400, badBody.getStatusCode().value());

        // Inactive membership cannot receive delegation.
        jdbcTemplate.update("UPDATE store_members SET status = 'INACTIVE' WHERE store_id = ? AND user_id = ?",
                store, ops.id());
        ResponseEntity<JsonNode> inactive = delegate(ops.token(), store, runId, "test-service-token");
        assertEquals(403, inactive.getStatusCode().value());

        // The access token helper still rejects delegation claims.
        String delegation = response.getBody().path("data").path("delegation_token").asText();
        boolean rejected = false;
        try {
            jwtService.verifyAccessToken(delegation);
        } catch (RuntimeException ex) {
            rejected = true;
        }
        assertTrue(rejected);
        assertNotNull(header);
    }

    private ResponseEntity<JsonNode> delegate(String accessToken, String storeId, String runId,
                                              String serviceToken) {
        HttpHeaders headers = TestHttpSupport.jsonHeaders();
        if (accessToken != null) {
            headers.setBearerAuth(accessToken);
        }
        if (serviceToken != null) {
            headers.set("X-Service-Token", serviceToken);
        }
        return TestHttpSupport.post(restTemplate, url("/api/internal/auth/delegation"),
                TestHttpSupport.map("store_id", storeId, "run_id", runId), headers);
    }
}
