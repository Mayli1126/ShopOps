package com.shopops.common.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

import java.util.Optional;

/** Reads the refresh cookie; duplicate same-name cookies (cookie tossing) are treated as invalid. */
public final class RefreshCookieResolver {
    private RefreshCookieResolver() {
    }

    public static Optional<String> resolve(HttpServletRequest request, AuthCookieFactory cookieFactory) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null || cookies.length == 0) {
            return Optional.empty();
        }
        String name = cookieFactory.cookieName();
        String value = null;
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                if (value != null) {
                    return Optional.empty();
                }
                value = cookie.getValue();
            }
        }
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(value);
    }
}
