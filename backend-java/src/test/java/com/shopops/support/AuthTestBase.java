package com.shopops.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.auth.service.PasswordService;
import com.shopops.common.id.UuidV7;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.DefaultResponseErrorHandler;
import org.springframework.web.client.RestTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Shared helpers for T06 integration tests. */
public abstract class AuthTestBase extends AbstractIntegrationTest {
    protected static final String PASSWORD = "test-password-123";

    @LocalServerPort
    protected int port;

    protected RestTemplate restTemplate;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    protected PasswordService passwordService;

    @BeforeEach
    void cleanAuthTables() {
        restTemplate = new RestTemplate(new JdkClientHttpRequestFactory());
        restTemplate.setErrorHandler(new DefaultResponseErrorHandler() {
            @Override
            public boolean hasError(ClientHttpResponse response) {
                return false;
            }
        });
        jdbcTemplate.update("DELETE FROM auth_sessions");
        jdbcTemplate.update("DELETE FROM audit_logs");
    }

    protected String url(String path) {
        return "http://localhost:" + port + path;
    }

    protected HttpHeaders headers(String ip, String bearer) {
        return TestHttpSupport.headers(ip, bearer, null, null);
    }

    protected RegisteredUser register(String prefix, String password) {
        return register(prefix, password, TestHttpSupport.uniqueIp());
    }

    protected RegisteredUser register(String prefix, String password, String ip) {
        String username = TestHttpSupport.uniqueUsername(prefix);
        ResponseEntity<JsonNode> response = TestHttpSupport.post(restTemplate,
                url("/api/auth/register"),
                TestHttpSupport.map("username", username, "password", password, "nickname", prefix),
                TestHttpSupport.headers(ip, null, null, null));
        assertEquals(201, response.getStatusCode().value(), String.valueOf(response.getBody()));
        String id = response.getBody().path("data").path("user").path("id").asText();
        return new RegisteredUser(id, username, password);
    }

    protected Session login(String username, String password) {
        return login(username, password, TestHttpSupport.uniqueIp());
    }

    protected Session login(String username, String password, String ip) {
        ResponseEntity<JsonNode> response = TestHttpSupport.post(restTemplate,
                url("/api/auth/login"),
                TestHttpSupport.map("username", username, "password", password),
                TestHttpSupport.headers(ip, null, null, null));
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode data = response.getBody().path("data");
        String accessToken = data.path("access_token").asText();
        String setCookie = TestHttpSupport.setCookie(response);
        TestHttpSupport.CookieInfo cookie = TestHttpSupport.parseCookie(setCookie);
        assertNotNull(cookie, "login must set refresh cookie");
        return new Session(accessToken, cookie.value(), cookie, response);
    }

    protected ResponseEntity<JsonNode> refresh(String rawRefreshCookie, String origin, String ip) {
        HttpHeaders headers = TestHttpSupport.headers(ip, null, origin, null);
        if (rawRefreshCookie != null) {
            headers.set(HttpHeaders.COOKIE, "shopops_refresh_token=" + rawRefreshCookie);
        }
        return TestHttpSupport.post(restTemplate, url("/api/auth/refresh"), null, headers);
    }

    protected RegisteredUser registerAndLogin(RegisteredUser user) {
        return user;
    }

    protected PlatformUser insertPlatformAdmin() {
        String username = TestHttpSupport.uniqueUsername("platform_admin");
        String password = "platform-pass-123";
        String id = UuidV7.nextString();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO users (id, username, password_hash, nickname, status, platform_role, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, 'ACTIVE', 'PLATFORM_ADMIN', ?, ?)",
                id, username, passwordService.hash(password), "platform", Timestamp.valueOf(now),
                Timestamp.valueOf(now));
        return new PlatformUser(id, username, password);
    }

    protected String createStore(String accessToken, String name) {
        ResponseEntity<JsonNode> response = TestHttpSupport.post(restTemplate, url("/api/stores"),
                TestHttpSupport.map("name", name),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), accessToken, null, null));
        assertEquals(201, response.getStatusCode().value(), String.valueOf(response.getBody()));
        return response.getBody().path("data").path("id").asText();
    }

    protected ResponseEntity<JsonNode> addMember(String adminToken, String storeId,
                                                 String userId, String role) {
        return TestHttpSupport.post(restTemplate, url("/api/stores/" + storeId + "/members"),
                TestHttpSupport.map("user_id", userId, "role", role),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), adminToken, null, null));
    }

    protected int countAudit(String action) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE action = ?", Integer.class, action);
        return count == null ? 0 : count;
    }

    public record RegisteredUser(String id, String username, String password) {
    }

    public record PlatformUser(String id, String username, String password) {
    }

    public record Session(String accessToken, String refreshRaw,
                             TestHttpSupport.CookieInfo cookie, ResponseEntity<JsonNode> response) {
    }
}
