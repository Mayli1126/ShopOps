package com.shopops.internal.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.security.JwtService;
import com.shopops.common.web.ErrorResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Authenticates run-delegation JWTs only for internal tool invoke and approval cancel paths. */
public class DelegationAuthenticationFilter extends OncePerRequestFilter {
    private static final String TOOL_INVOKE_PATH = "/api/internal/tools/invoke";
    private static final java.util.regex.Pattern APPROVAL_CANCEL_PATH =
            java.util.regex.Pattern.compile("^/api/internal/approvals/[^/]+/cancel$");

    private final JwtService jwtService;
    private final ObjectMapper objectMapper;

    public DelegationAuthenticationFilter(JwtService jwtService, ObjectMapper objectMapper) {
        this.jwtService = jwtService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return !TOOL_INVOKE_PATH.equals(uri)
                && !APPROVAL_CANCEL_PATH.matcher(uri).matches();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            filterChain.doFilter(request, response);
            return;
        }
        String token = header.substring("Bearer ".length()).trim();
        if (token.isEmpty()) {
            filterChain.doFilter(request, response);
            return;
        }
        try {
            JwtService.VerifiedDelegation verified = jwtService.verifyDelegationToken(token);
            DelegationPrincipal principal = new DelegationPrincipal(verified.userId(),
                    verified.storeId(), verified.runId(), verified.scope(), verified.jti(),
                    verified.issuedAt(), verified.expiresAt());
            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(principal, null,
                            List.of(new SimpleGrantedAuthority("ROLE_DELEGATION")));
            SecurityContextHolder.getContext().setAuthentication(authentication);
            filterChain.doFilter(request, response);
        } catch (ApiException ex) {
            SecurityContextHolder.clearContext();
            writeError(response, ex);
        }
    }

    private void writeError(HttpServletResponse response, ApiException ex) throws IOException {
        response.setStatus(ex.getErrorCode().httpStatus());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), ErrorResponse.of(ex.getErrorCode(),
                ex.getMessage(), ex.getDetails()));
    }
}
