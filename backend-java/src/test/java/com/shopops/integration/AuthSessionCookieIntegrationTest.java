package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.support.AuthTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthSessionCookieIntegrationTest extends AuthTestBase {
    private static final String ORIGIN = "http://localhost";

    @Test
    void refreshRotatesCookieInvalidatesOldTokenAndLogoutClearsCookie() {
        RegisteredUser user = register("refresh", PASSWORD);
        Session session = login(user.username(), PASSWORD);
        String oldRaw = session.refreshRaw();

        ResponseEntity<JsonNode> rotated = refresh(oldRaw, ORIGIN, TestHttpSupport.uniqueIp());
        assertEquals(200, rotated.getStatusCode().value(), String.valueOf(rotated.getBody()));
        JsonNode data = rotated.getBody().path("data");
        assertEquals("Bearer", data.path("token_type").asText());
        assertEquals(900, data.path("expires_in").asInt());
        assertFalse(data.has("refresh_token"));
        assertFalse(rotated.getBody().toString().contains(oldRaw));

        HttpHeaders headers = rotated.getHeaders();
        List<String> setCookies = headers.get(HttpHeaders.SET_COOKIE);
        assertNotNull(setCookies);
        assertFalse(setCookies.isEmpty());
        TestHttpSupport.CookieInfo newCookie = TestHttpSupport.parseCookie(setCookies.get(0));
        assertNotNull(newCookie);
        assertEquals("shopops_refresh_token", newCookie.name());
        assertNotEquals(oldRaw, newCookie.value());
        assertTrue(newCookie.hasFlag("httponly"));
        assertEquals("Lax", newCookie.attribute("samesite"));
        assertEquals("/api/auth", newCookie.attribute("path"));
        assertEquals("604800", newCookie.attribute("max-age"));

        ResponseEntity<JsonNode> reuse = refresh(oldRaw, ORIGIN, TestHttpSupport.uniqueIp());
        assertEquals(401, reuse.getStatusCode().value());
        assertEquals("UNAUTHORIZED", reuse.getBody().path("code").asText());
        assertTrue(reuse.getHeaders().getFirst(HttpHeaders.SET_COOKIE) == null);

        ResponseEntity<JsonNode> chained = refresh(newCookie.value(), ORIGIN, TestHttpSupport.uniqueIp());
        assertEquals(200, chained.getStatusCode().value());
        TestHttpSupport.CookieInfo newest = TestHttpSupport.parseCookie(TestHttpSupport.setCookie(chained));
        assertNotNull(newest);
        assertNotEquals(newCookie.value(), newest.value());

        Integer active = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM auth_sessions WHERE user_id = ? AND revoked_at IS NULL",
                Integer.class, user.id());
        assertEquals(1, active);
        assertEquals(2, countAudit("AUTH_REFRESH_ROTATED"));

        HttpHeaders logoutHeaders = TestHttpSupport.headers(TestHttpSupport.uniqueIp(),
                chained.getBody().path("data").path("access_token").asText(), ORIGIN, null);
        logoutHeaders.set(HttpHeaders.COOKIE, "shopops_refresh_token=" + newest.value());
        ResponseEntity<JsonNode> logout = TestHttpSupport.post(restTemplate,
                url("/api/auth/logout"), null, logoutHeaders);
        assertEquals(200, logout.getStatusCode().value(), String.valueOf(logout.getBody()));
        TestHttpSupport.CookieInfo cleared = TestHttpSupport.parseCookie(TestHttpSupport.setCookie(logout));
        assertNotNull(cleared);
        assertEquals("shopops_refresh_token", cleared.name());
        assertEquals("", cleared.value());
        assertEquals("0", cleared.attribute("max-age"));

        ResponseEntity<JsonNode> afterLogout = refresh(newest.value(), ORIGIN, TestHttpSupport.uniqueIp());
        assertEquals(401, afterLogout.getStatusCode().value());
        assertEquals(1, countAudit("AUTH_LOGOUT"));

        // Access token remains valid until short TTL expiry; membership is revalidated live by ops APIs.
        ResponseEntity<JsonNode> me = TestHttpSupport.get(restTemplate, url("/api/auth/me"),
                headers(TestHttpSupport.uniqueIp(),
                        chained.getBody().path("data").path("access_token").asText()));
        assertEquals(200, me.getStatusCode().value());
    }

    @Test
    void refreshRequiresCookieAndIgnoresBodyToken() {
        RegisteredUser user = register("cookieonly", PASSWORD);
        Session session = login(user.username(), PASSWORD);

        ResponseEntity<JsonNode> missing = refresh(null, ORIGIN, TestHttpSupport.uniqueIp());
        assertEquals(401, missing.getStatusCode().value());
        assertEquals("UNAUTHORIZED", missing.getBody().path("code").asText());

        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, ORIGIN, null);
        ResponseEntity<JsonNode> bodyOnly = TestHttpSupport.post(restTemplate, url("/api/auth/refresh"),
                TestHttpSupport.map("refresh_token", session.refreshRaw()), headers);
        assertEquals(401, bodyOnly.getStatusCode().value());
        assertEquals("UNAUTHORIZED", bodyOnly.getBody().path("code").asText());

        ResponseEntity<JsonNode> malformed = refresh("not-a-real-token", ORIGIN, TestHttpSupport.uniqueIp());
        assertEquals(401, malformed.getStatusCode().value());
    }

    @Test
    void logoutWithoutCookieStillClearsCookie() {
        RegisteredUser user = register("logout", PASSWORD);
        Session session = login(user.username(), PASSWORD);
        ResponseEntity<JsonNode> logout = TestHttpSupport.post(restTemplate, url("/api/auth/logout"), null,
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), session.accessToken(), ORIGIN, null));
        assertEquals(200, logout.getStatusCode().value());
        TestHttpSupport.CookieInfo cleared = TestHttpSupport.parseCookie(TestHttpSupport.setCookie(logout));
        assertNotNull(cleared);
        assertEquals("", cleared.value());
        assertEquals("0", cleared.attribute("max-age"));
    }

    @Test
    void originAndRefererChecksProtectRefreshAndLogout() {
        RegisteredUser user = register("csrf", PASSWORD);
        Session session = login(user.username(), PASSWORD);
        String raw = session.refreshRaw();

        ResponseEntity<JsonNode> evilOrigin = refresh(raw, "http://evil.example", TestHttpSupport.uniqueIp());
        assertEquals(401, evilOrigin.getStatusCode().value());
        assertEquals("UNAUTHORIZED", evilOrigin.getBody().path("code").asText());
        assertTrue(evilOrigin.getHeaders().getFirst(HttpHeaders.SET_COOKIE) == null);
        assertEquals(1, countAudit("AUTH_REFRESH_DENIED"));

        ResponseEntity<JsonNode> nullOrigin = refresh(raw, "null", TestHttpSupport.uniqueIp());
        assertEquals(401, nullOrigin.getStatusCode().value());

        HttpHeaders evilReferer = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null);
        evilReferer.set(HttpHeaders.COOKIE, "shopops_refresh_token=" + raw);
        evilReferer.set(HttpHeaders.REFERER, "http://evil.example/page");
        ResponseEntity<JsonNode> refererResponse = TestHttpSupport.post(restTemplate,
                url("/api/auth/refresh"), null, evilReferer);
        assertEquals(401, refererResponse.getStatusCode().value());

        // Rejected CSRF must not have consumed the session; the legitimate same-origin request succeeds.
        ResponseEntity<JsonNode> allowed = refresh(raw, ORIGIN, TestHttpSupport.uniqueIp());
        assertEquals(200, allowed.getStatusCode().value());
        TestHttpSupport.CookieInfo rotated = TestHttpSupport.parseCookie(TestHttpSupport.setCookie(allowed));
        assertNotNull(rotated);

        HttpHeaders evilLogout = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), session.accessToken(),
                "http://evil.example", null);
        evilLogout.set(HttpHeaders.COOKIE, "shopops_refresh_token=" + rotated.value());
        ResponseEntity<JsonNode> logoutDenied = TestHttpSupport.post(restTemplate,
                url("/api/auth/logout"), null, evilLogout);
        assertEquals(403, logoutDenied.getStatusCode().value());
        assertEquals("FORBIDDEN", logoutDenied.getBody().path("code").asText());
        assertTrue(logoutDenied.getHeaders().getFirst(HttpHeaders.SET_COOKIE) == null);

        ResponseEntity<JsonNode> stillValid = refresh(rotated.value(), ORIGIN, TestHttpSupport.uniqueIp());
        assertEquals(200, stillValid.getStatusCode().value());

        // Non-browser requests without Origin/Referer remain allowed.
        TestHttpSupport.CookieInfo latestCookie =
                TestHttpSupport.parseCookie(TestHttpSupport.setCookie(stillValid));
        assertNotNull(latestCookie);
        ResponseEntity<JsonNode> noOrigin = refresh(latestCookie.value(), null, TestHttpSupport.uniqueIp());
        assertEquals(200, noOrigin.getStatusCode().value());
    }

    @Test
    void concurrentRefreshAllowsExactlyOneRotation() throws Exception {
        RegisteredUser user = register("concurrent", PASSWORD);
        Session session = login(user.username(), PASSWORD);
        String raw = session.refreshRaw();
        String ip = TestHttpSupport.uniqueIp();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(executor.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return refresh(raw, ORIGIN, ip);
                }));
            }
            start.countDown();
            int success = 0;
            int unauthorized = 0;
            String winningCookie = null;
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                ResponseEntity<JsonNode> response = future.get(15, TimeUnit.SECONDS);
                int status = response.getStatusCode().value();
                if (status == 200) {
                    success++;
                    TestHttpSupport.CookieInfo cookie =
                            TestHttpSupport.parseCookie(TestHttpSupport.setCookie(response));
                    winningCookie = cookie.value();
                } else if (status == 401) {
                    unauthorized++;
                }
            }
            assertEquals(1, success);
            assertEquals(1, unauthorized);
            assertNotNull(winningCookie);
            Integer active = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM auth_sessions WHERE user_id = ? AND revoked_at IS NULL",
                    Integer.class, user.id());
            assertEquals(1, active);
            ResponseEntity<JsonNode> next = refresh(winningCookie, ORIGIN, TestHttpSupport.uniqueIp());
            assertEquals(200, next.getStatusCode().value());
        } finally {
            executor.shutdownNow();
        }
    }
}
