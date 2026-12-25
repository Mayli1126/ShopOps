package com.shopops.common.security;

import com.shopops.auth.repository.UserRepository;
import com.shopops.auth.repository.UserRow;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * Parses Authorization: Bearer access JWT, verifies signature/claims and loads the live ACTIVE
 * user row. Invalid tokens leave the request anonymous so Spring Security's entry point returns
 * the unified 401 UNAUTHORIZED envelope on protected paths.
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {
    private final JwtService jwtService;
    private final UserRepository userRepository;

    public JwtAuthenticationFilter(JwtService jwtService, UserRepository userRepository) {
        this.jwtService = jwtService;
        this.userRepository = userRepository;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring("Bearer ".length()).trim();
            if (!token.isEmpty()) {
                try {
                    JwtService.VerifiedJwt verified = jwtService.verifyAccessToken(token);
                    Optional<UserRow> user = userRepository.findById(verified.userId());
                    if (user.isPresent() && user.get().isActive()
                            && verified.platformRole().equals(user.get().platformRole())) {
                        UserRow row = user.get();
                        AuthenticatedUser principal = new AuthenticatedUser(
                                row.id(), row.username(), row.platformRole(), verified.jti(), verified.expiresAt());
                        UsernamePasswordAuthenticationToken authentication =
                                new UsernamePasswordAuthenticationToken(
                                        principal, null,
                                        List.of(new SimpleGrantedAuthority("ROLE_" + row.platformRole()),
                                                new SimpleGrantedAuthority("ROLE_AUTHENTICATED")));
                        SecurityContextHolder.getContext().setAuthentication(authentication);
                    }
                } catch (RuntimeException ex) {
                    // Leave anonymous; unified 401 is produced by the security entry point.
                    SecurityContextHolder.clearContext();
                }
            }
        }
        filterChain.doFilter(request, response);
    }
}
