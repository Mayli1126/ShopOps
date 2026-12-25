package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.support.AuthTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthIntegrationTest extends AuthTestBase {

    @Test
    void registerCreatesConsumerWithBcrypt12AndNoSecrets() throws Exception {
        RegisteredUser user = register("reg", PASSWORD);
        JsonNode responseData = TestHttpSupport.post(restTemplate, url("/api/auth/register"),
                TestHttpSupport.map("username", TestHttpSupport.uniqueUsername("dup"), "password", PASSWORD),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null)).getBody().path("data");
        assertNotNull(responseData);
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT username, password_hash, status, platform_role FROM users WHERE id = ?", user.id());
        String hash = String.valueOf(row.get("password_hash"));
        assertTrue(hash.startsWith("$2a$12$") || hash.startsWith("$2b$12$"), "BCrypt cost 12 required");
        assertNotEquals(PASSWORD, hash);
        assertEquals("ACTIVE", row.get("status"));
        assertEquals("NONE", row.get("platform_role"));
        Map<String, Object> audit = jdbcTemplate.queryForMap(
                "SELECT store_id, actor_type, action, after_json FROM audit_logs "
                        + "WHERE action = 'AUTH_REGISTER' AND actor_id = ?", user.id());
        assertEquals(SecurityAuditService.GLOBAL_AUDIT_STORE_ID, audit.get("store_id"));
        assertFalse(String.valueOf(audit.get("after_json")).contains(PASSWORD));
    }

    @Test
    void registerValidationDuplicateAndPlatformRoleInjectionAreRejected() {
        String username = TestHttpSupport.uniqueUsername("val");
        ResponseEntity<JsonNode> created = TestHttpSupport.post(restTemplate, url("/api/auth/register"),
                TestHttpSupport.map("username", username, "password", PASSWORD),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null));
        assertEquals(201, created.getStatusCode().value());
        assertNull(created.getBody().path("data").path("refresh_token").textValue());
        assertFalse(created.getBody().toString().contains(PASSWORD));
        assertFalse(created.getBody().toString().contains("password"));

        ResponseEntity<JsonNode> duplicate = TestHttpSupport.post(restTemplate, url("/api/auth/register"),
                TestHttpSupport.map("username", username, "password", PASSWORD),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null));
        assertEquals(400, duplicate.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", duplicate.getBody().path("code").asText());
        assertEquals("username", duplicate.getBody().path("details").path("field").asText());

        ResponseEntity<JsonNode> shortPassword = TestHttpSupport.post(restTemplate, url("/api/auth/register"),
                TestHttpSupport.map("username", TestHttpSupport.uniqueUsername("short"), "password", "short"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null));
        assertEquals(400, shortPassword.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", shortPassword.getBody().path("code").asText());

        ResponseEntity<JsonNode> platformInjection = TestHttpSupport.post(restTemplate, url("/api/auth/register"),
                TestHttpSupport.map("username", TestHttpSupport.uniqueUsername("inject"), "password", PASSWORD,
                        "platform_role", "PLATFORM_ADMIN"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null));
        assertEquals(400, platformInjection.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", platformInjection.getBody().path("code").asText());
    }

    @Test
    void loginFailureDoesNotRevealAccountExistenceAndAuditsMasked() {
        RegisteredUser user = register("enum", PASSWORD);
        ResponseEntity<JsonNode> unknown = TestHttpSupport.post(restTemplate, url("/api/auth/login"),
                TestHttpSupport.map("username", TestHttpSupport.uniqueUsername("missing"), "password", PASSWORD),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null));
        ResponseEntity<JsonNode> wrongPassword = TestHttpSupport.post(restTemplate, url("/api/auth/login"),
                TestHttpSupport.map("username", user.username(), "password", "wrong-password-123"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null));
        assertEquals(401, unknown.getStatusCode().value());
        assertEquals(401, wrongPassword.getStatusCode().value());
        assertEquals("UNAUTHORIZED", unknown.getBody().path("code").asText());
        assertEquals(unknown.getBody().path("code").asText(), wrongPassword.getBody().path("code").asText());
        assertEquals(unknown.getBody().path("message").asText(), wrongPassword.getBody().path("message").asText());

        List<Map<String, Object>> failedAudits = jdbcTemplate.queryForList(
                "SELECT after_json FROM audit_logs WHERE action = 'AUTH_LOGIN_FAILED'");
        assertFalse(failedAudits.isEmpty());
        for (Map<String, Object> row : failedAudits) {
            String json = String.valueOf(row.get("after_json"));
            assertFalse(json.contains(PASSWORD));
            assertFalse(json.contains("wrong-password-123"));
            assertFalse(json.contains(user.username()));
        }
    }

    @Test
    void loginReturnsAccessTokenAndHttpOnlyCookieWithExactClaimsAndJwks() throws Exception {
        RegisteredUser user = register("login", PASSWORD);
        Session session = login(user.username(), PASSWORD);
        TestHttpSupport.CookieInfo cookie = session.cookie();
        assertEquals("shopops_refresh_token", cookie.name());
        assertNotNull(cookie.value());
        assertTrue(cookie.value().length() >= 43);
        assertTrue(cookie.hasFlag("httponly"));
        assertEquals("Lax", cookie.attribute("samesite"));
        assertEquals("/api/auth", cookie.attribute("path"));
        assertEquals("604800", cookie.attribute("max-age"));
        assertFalse(cookie.hasFlag("secure"), "test profile disables Secure for local HTTP");

        JsonNode body = session.response().getBody();
        JsonNode data = body.path("data");
        assertEquals("Bearer", data.path("token_type").asText());
        assertEquals(900, data.path("expires_in").asInt());
        assertFalse(data.has("refresh_token"));
        assertFalse(body.toString().contains(cookie.value()));
        assertEquals(200, session.response().getStatusCode().value());

        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(cookie.value().getBytes(StandardCharsets.UTF_8)));
        Map<String, Object> sessionRow = jdbcTemplate.queryForMap(
                "SELECT refresh_token_hash, expires_at, ip FROM auth_sessions WHERE user_id = ?", user.id());
        assertEquals(hash, sessionRow.get("refresh_token_hash"));
        assertFalse(String.valueOf(sessionRow.get("refresh_token_hash")).contains(cookie.value()));

        String accessToken = data.path("access_token").asText();
        JsonNode header = TestHttpSupport.decodeJwtPart(accessToken, 0);
        JsonNode claims = TestHttpSupport.decodeJwtPart(accessToken, 1);
        assertEquals("RS256", header.path("alg").asText());
        assertFalse(header.path("kid").asText().isBlank());
        assertEquals(user.id(), claims.path("sub").asText());
        assertFalse(claims.path("jti").asText().isBlank());
        assertEquals("NONE", claims.path("platform_role").asText());
        assertEquals("shopops", claims.path("iss").asText());
        assertEquals("shopops-api", claims.path("aud").asText());
        long expectedExp = Instant.now().getEpochSecond() + 900;
        assertTrue(Math.abs(claims.path("exp").asLong() - expectedExp) <= 5);
        assertFalse(claims.has("roles"));
        assertFalse(claims.has("stores"));

        ResponseEntity<JsonNode> jwks = TestHttpSupport.get(restTemplate, url("/api/auth/jwks"),
                headers(TestHttpSupport.uniqueIp(), null));
        assertEquals(200, jwks.getStatusCode().value());
        JsonNode keys = jwks.getBody().path("data").path("keys");
        assertEquals(1, keys.size());
        JsonNode key = keys.get(0);
        assertEquals("RSA", key.path("kty").asText());
        assertEquals("sig", key.path("use").asText());
        assertEquals("RS256", key.path("alg").asText());
        assertEquals(header.path("kid").asText(), key.path("kid").asText());
        assertFalse(key.path("n").asText().isBlank());
        assertFalse(key.path("e").asText().isBlank());
        for (String privateField : List.of("d", "p", "q", "dp", "dq", "qi")) {
            assertFalse(key.has(privateField), "JWKS must not expose " + privateField);
        }

        ResponseEntity<JsonNode> me = TestHttpSupport.get(restTemplate,
                url("/api/auth/me"), headers(TestHttpSupport.uniqueIp(), accessToken));
        assertEquals(200, me.getStatusCode().value());
        assertEquals(user.id(), me.getBody().path("data").path("user").path("id").asText());
        assertEquals("NONE", me.getBody().path("data").path("user").path("platform_role").asText());
        assertEquals(0, me.getBody().path("data").path("stores").size());

        String tampered = accessToken.substring(0, accessToken.length() - 2)
                + (accessToken.endsWith("AA") ? "BB" : "AA");
        ResponseEntity<JsonNode> tamperedResponse = TestHttpSupport.get(restTemplate,
                url("/api/auth/me"), headers(TestHttpSupport.uniqueIp(), tampered));
        assertEquals(401, tamperedResponse.getStatusCode().value());
        assertEquals("UNAUTHORIZED", tamperedResponse.getBody().path("code").asText());

        ResponseEntity<JsonNode> anonymous = TestHttpSupport.get(restTemplate, url("/api/auth/me"),
                headers(TestHttpSupport.uniqueIp(), null));
        assertEquals(401, anonymous.getStatusCode().value());
        assertEquals("UNAUTHORIZED", anonymous.getBody().path("code").asText());

        Map<String, Object> successAudit = jdbcTemplate.queryForMap(
                "SELECT store_id, after_json FROM audit_logs WHERE action = 'AUTH_LOGIN_SUCCESS' AND actor_id = ?",
                user.id());
        assertEquals(SecurityAuditService.GLOBAL_AUDIT_STORE_ID, successAudit.get("store_id"));
        assertFalse(String.valueOf(successAudit.get("after_json")).contains(cookie.value()));
        assertFalse(String.valueOf(successAudit.get("after_json")).contains(accessToken));
    }

    @Test
    void disabledUserCannotLoginAndExistingAccessTokenIsRejected() {
        RegisteredUser user = register("disabled", PASSWORD);
        Session session = login(user.username(), PASSWORD);
        jdbcTemplate.update("UPDATE users SET status = 'DISABLED' WHERE id = ?", user.id());
        ResponseEntity<JsonNode> loginResponse = TestHttpSupport.post(restTemplate, url("/api/auth/login"),
                TestHttpSupport.map("username", user.username(), "password", PASSWORD),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null));
        assertEquals(401, loginResponse.getStatusCode().value());
        ResponseEntity<JsonNode> me = TestHttpSupport.get(restTemplate, url("/api/auth/me"),
                headers(TestHttpSupport.uniqueIp(), session.accessToken()));
        assertEquals(401, me.getStatusCode().value());
    }
}
