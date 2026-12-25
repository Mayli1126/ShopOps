package com.shopops.common.security;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Resolves the client IP for auth_sessions.ip and rate-limit dimensions. Behind Nginx the
 * X-Forwarded-For/X-Real-IP headers carry the client address; direct callers fall back to remoteAddr.
 */
public final class ClientIpResolver {
    private ClientIpResolver() {
    }

    public static String resolve(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String first = forwarded.split(",")[0].trim();
            if (!first.isEmpty()) {
                return truncate(first);
            }
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return truncate(realIp.trim());
        }
        return truncate(request.getRemoteAddr() == null ? "unknown" : request.getRemoteAddr());
    }

    private static String truncate(String value) {
        return value.length() > 64 ? value.substring(0, 64) : value;
    }
}
