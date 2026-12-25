package com.shopops.common.security;

import com.shopops.common.config.AuthProperties;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Builds the D17 refresh-token cookie: HttpOnly; SameSite=Lax; Path=/api/auth; Max-Age=7d;
 * Secure in production (configurable, off for local HTTP dev/test). No Domain attribute.
 */
@Component
public class AuthCookieFactory {
    private final AuthProperties properties;

    public AuthCookieFactory(AuthProperties properties) {
        this.properties = properties;
    }

    public String issueHeader(String rawToken) {
        AuthProperties.Cookie cookie = properties.getCookie();
        ResponseCookie responseCookie = ResponseCookie.from(cookie.getName(), rawToken)
                .httpOnly(true)
                .secure(isSecure())
                .sameSite(cookie.getSameSite())
                .path(cookie.getPath())
                .maxAge(Duration.ofDays(properties.getRefreshTokenTtlDays()))
                .build();
        return responseCookie.toString();
    }

    public String clearHeader() {
        AuthProperties.Cookie cookie = properties.getCookie();
        ResponseCookie responseCookie = ResponseCookie.from(cookie.getName(), "")
                .httpOnly(true)
                .secure(isSecure())
                .sameSite(cookie.getSameSite())
                .path(cookie.getPath())
                .maxAge(0)
                .build();
        return responseCookie.toString();
    }

    public boolean isSecure() {
        Boolean configured = properties.getCookie().getSecure();
        if (configured != null) {
            return configured;
        }
        String env = properties.getEnvironment() == null ? "dev" : properties.getEnvironment().trim();
        return !("dev".equalsIgnoreCase(env) || "test".equalsIgnoreCase(env)
                || "local".equalsIgnoreCase(env));
    }

    public String cookieName() {
        return properties.getCookie().getName();
    }
}
