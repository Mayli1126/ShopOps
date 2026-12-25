package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.auth.rate.RedisMiniClient;
import com.shopops.support.AuthTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthRateLimitIntegrationTest extends AuthTestBase {

    @Test
    void loginFailuresAreLimitedPerUsernameAndReturnRetryAfter() {
        RegisteredUser user = register("ratelimit", PASSWORD);
        String ip = TestHttpSupport.uniqueIp();
        for (int i = 0; i < 5; i++) {
            ResponseEntity<JsonNode> failed = TestHttpSupport.post(restTemplate, url("/api/auth/login"),
                    TestHttpSupport.map("username", user.username(), "password", "wrong-password-123"),
                    TestHttpSupport.headers(ip, null, null, null));
            assertEquals(401, failed.getStatusCode().value(), "attempt " + i);
        }
        ResponseEntity<JsonNode> limited = TestHttpSupport.post(restTemplate, url("/api/auth/login"),
                TestHttpSupport.map("username", user.username(), "password", "wrong-password-123"),
                TestHttpSupport.headers(ip, null, null, null));
        assertEquals(429, limited.getStatusCode().value());
        assertEquals("RATE_LIMITED", limited.getBody().path("code").asText());
        String retryAfter = limited.getHeaders().getFirst("Retry-After");
        assertNotNull(retryAfter);
        assertTrue(Long.parseLong(retryAfter) > 0);

        ResponseEntity<JsonNode> correctButLimited = TestHttpSupport.post(restTemplate, url("/api/auth/login"),
                TestHttpSupport.map("username", user.username(), "password", PASSWORD),
                TestHttpSupport.headers(ip, null, null, null));
        assertEquals(429, correctButLimited.getStatusCode().value());
    }


    @Test
    @SuppressWarnings("unchecked")
    void redisKeysContainOnlyHashedIdentifiers() {
        String ip = TestHttpSupport.uniqueIp();
        String username = TestHttpSupport.uniqueUsername("redishash");
        ResponseEntity<JsonNode> response = TestHttpSupport.post(restTemplate, url("/api/auth/register"),
                TestHttpSupport.map("username", username, "password", PASSWORD),
                TestHttpSupport.headers(ip, null, null, null));
        assertEquals(201, response.getStatusCode().value());
        RedisMiniClient client = new RedisMiniClient("redis://" + REDIS.getHost() + ":"
                + REDIS.getMappedPort(6379) + "/0");
        Object result = client.command(List.of("KEYS", "shopops:auth:rl:*"));
        assertTrue(result instanceof List<?>);
        List<String> keys = (List<String>) result;
        assertFalse(keys.isEmpty());
        for (String key : keys) {
            assertFalse(key.contains(ip), "raw IP must not appear in Redis keys");
            assertFalse(key.contains(username), "raw username must not appear in Redis keys");
        }
    }

    @Test
    void registrationIsLimitedPerIp() {
        String ip = TestHttpSupport.uniqueIp();
        for (int i = 0; i < 5; i++) {
            ResponseEntity<JsonNode> response = TestHttpSupport.post(restTemplate, url("/api/auth/register"),
                    TestHttpSupport.map("username", TestHttpSupport.uniqueUsername("reglimit"),
                            "password", PASSWORD),
                    TestHttpSupport.headers(ip, null, null, null));
            assertEquals(201, response.getStatusCode().value(), "register " + i);
        }
        ResponseEntity<JsonNode> limited = TestHttpSupport.post(restTemplate, url("/api/auth/register"),
                TestHttpSupport.map("username", TestHttpSupport.uniqueUsername("reglimit"), "password", PASSWORD),
                TestHttpSupport.headers(ip, null, null, null));
        assertEquals(429, limited.getStatusCode().value());
        assertEquals("RATE_LIMITED", limited.getBody().path("code").asText());
        assertNotNull(limited.getHeaders().getFirst("Retry-After"));
    }
}
