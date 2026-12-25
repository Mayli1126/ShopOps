package com.shopops.common.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.web.ErrorResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Runs before Spring Security/CORS so cookie-backed auth endpoints return the unified error
 * envelope on Origin/Referer mismatch (D17). Same-origin requests in the allowed list proceed
 * through CORS/controller checks normally.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AuthCsrfFilter extends OncePerRequestFilter {
    private static final String REFRESH_PATH = "/api/auth/refresh";
    private static final String LOGOUT_PATH = "/api/auth/logout";

    private final SameOriginGuard sameOriginGuard;
    private final SecurityAuditService securityAuditService;
    private final ObjectMapper objectMapper;

    public AuthCsrfFilter(SameOriginGuard sameOriginGuard,
                          SecurityAuditService securityAuditService,
                          ObjectMapper objectMapper) {
        this.sameOriginGuard = sameOriginGuard;
        this.securityAuditService = securityAuditService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = request.getRequestURI();
        boolean refresh = REFRESH_PATH.equals(path);
        boolean logout = LOGOUT_PATH.equals(path);
        if ((refresh || logout) && !"OPTIONS".equalsIgnoreCase(request.getMethod())
                && !sameOriginGuard.isAllowed(request)) {
            ErrorCode code = refresh ? ErrorCode.UNAUTHORIZED : ErrorCode.FORBIDDEN;
            if (refresh) {
                securityAuditService.recordRefreshDenied("origin_mismatch", null);
            } else {
                securityAuditService.recordGlobalIndependent("AUTH_LOGOUT_DENIED", "ANONYMOUS", null,
                        "AUTH", UuidV7.nextString(), null, Map.of("reason", "origin_mismatch"));
            }
            response.setStatus(code.httpStatus());
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            objectMapper.writeValue(response.getOutputStream(),
                    ErrorResponse.of(code, code.description(), Map.of("reason", "origin_mismatch")));
            return;
        }
        filterChain.doFilter(request, response);
    }
}
