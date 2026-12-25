package com.shopops.common.security;

import com.shopops.common.config.AuthProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthCookieFactoryTest {

    @Test
    void devCookieIsHttpOnlySameSiteLaxPathScopedWithoutSecure() {
        AuthProperties properties = new AuthProperties();
        properties.getCookie().setSecure(false);
        AuthCookieFactory factory = new AuthCookieFactory(properties);
        String header = factory.issueHeader("raw-token");
        assertTrue(header.startsWith("shopops_refresh_token=raw-token"));
        assertTrue(header.contains("HttpOnly"));
        assertTrue(header.contains("SameSite=Lax"));
        assertTrue(header.contains("Path=/api/auth"));
        assertTrue(header.contains("Max-Age=604800"));
        assertFalse(header.contains("Secure"));
        assertFalse(header.contains("Domain="));
    }

    @Test
    void productionCookieAddsSecureAndClearUsesMaxAgeZero() {
        AuthProperties properties = new AuthProperties();
        properties.setEnvironment("prod");
        AuthCookieFactory factory = new AuthCookieFactory(properties);
        String issued = factory.issueHeader("raw-token");
        assertTrue(issued.contains("Secure"));
        assertTrue(issued.contains("HttpOnly"));
        assertTrue(issued.contains("SameSite=Lax"));
        assertTrue(issued.contains("Path=/api/auth"));
        String cleared = factory.clearHeader();
        assertTrue(cleared.startsWith("shopops_refresh_token=;"));
        assertTrue(cleared.contains("Max-Age=0"));
        assertTrue(cleared.contains("Path=/api/auth"));
        assertTrue(cleared.contains("HttpOnly"));
    }
}
