package com.shopops.common.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * CSRF defense for cookie-backed auth endpoints (D17): validates Origin first, then Referer,
 * against the configured exact-origin allowlist (same list as CORS). Missing Origin/Referer is
 * allowed for non-browser clients; "Origin: null" and mismatches are rejected.
 */
@Component
public class SameOriginGuard {
    private final Set<String> allowedOrigins;

    public SameOriginGuard(@Value("${shopops.cors.allowed-origins:http://localhost,http://127.0.0.1}")
                           String allowedOrigins) {
        Set<String> normalized = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .map(SameOriginGuard::normalizeOrigin)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (normalized.stream().anyMatch(value -> "*".equals(value) || value.contains("*"))) {
            throw new IllegalStateException("Wildcard CORS origin is not allowed with credentials");
        }
        this.allowedOrigins = Set.copyOf(normalized);
    }

    public boolean isAllowed(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin != null) {
            if (origin.isBlank() || "null".equalsIgnoreCase(origin.trim())) {
                return false;
            }
            String normalized = normalizeOrigin(origin);
            return normalized != null && allowedOrigins.contains(normalized);
        }
        String referer = request.getHeader("Referer");
        if (referer != null) {
            if (referer.isBlank()) {
                return false;
            }
            String refererOrigin = originFromUrl(referer);
            return refererOrigin != null && allowedOrigins.contains(refererOrigin);
        }
        return true;
    }

    public boolean isAllowedOrigin(String origin) {
        if (origin == null || origin.isBlank() || "null".equalsIgnoreCase(origin.trim())) {
            return false;
        }
        String normalized = normalizeOrigin(origin);
        return normalized != null && allowedOrigins.contains(normalized);
    }

    public Set<String> allowedOrigins() {
        return allowedOrigins;
    }

    private static String originFromUrl(String url) {
        try {
            URI uri = URI.create(url.trim());
            if (uri.getScheme() == null || uri.getHost() == null) {
                return null;
            }
            return normalizeOrigin(uri.getScheme() + "://" + uri.getHost()
                    + (uri.getPort() == -1 ? "" : ":" + uri.getPort()));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    static String normalizeOrigin(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.endsWith("/") && value.indexOf("://") == value.length() - 2) {
            return null;
        }
        if (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || uri.getPath() != null && !uri.getPath().isEmpty()) {
                return null;
            }
            int port = uri.getPort();
            String normalizedScheme = scheme.toLowerCase(Locale.ROOT);
            String normalizedHost = host.toLowerCase(Locale.ROOT);
            boolean defaultPort = (port == 80 && "http".equals(normalizedScheme))
                    || (port == 443 && "https".equals(normalizedScheme));
            String portPart = (port == -1 || defaultPort) ? "" : ":" + port;
            return normalizedScheme + "://" + normalizedHost + portPart;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
