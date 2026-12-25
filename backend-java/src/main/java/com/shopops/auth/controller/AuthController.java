package com.shopops.auth.controller;

import com.shopops.auth.dto.AuthTokensResponse;
import com.shopops.auth.dto.LoginRequest;
import com.shopops.auth.dto.MeResponse;
import com.shopops.auth.dto.RegisterRequest;
import com.shopops.auth.rate.AuthRateLimitService;
import com.shopops.auth.service.AuthService;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.security.AuthCookieFactory;
import com.shopops.common.security.AuthenticatedUser;
import com.shopops.common.security.ClientIpResolver;
import com.shopops.common.security.JwtKeyProvider;
import com.shopops.common.security.RefreshCookieResolver;
import com.shopops.common.security.SameOriginGuard;
import com.shopops.common.web.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService authService;
    private final AuthRateLimitService rateLimitService;
    private final AuthCookieFactory cookieFactory;
    private final SameOriginGuard sameOriginGuard;
    private final SecurityAuditService securityAuditService;
    private final JwtKeyProvider jwtKeyProvider;

    public AuthController(AuthService authService,
                          AuthRateLimitService rateLimitService,
                          AuthCookieFactory cookieFactory,
                          SameOriginGuard sameOriginGuard,
                          SecurityAuditService securityAuditService,
                          JwtKeyProvider jwtKeyProvider) {
        this.authService = authService;
        this.rateLimitService = rateLimitService;
        this.cookieFactory = cookieFactory;
        this.sameOriginGuard = sameOriginGuard;
        this.securityAuditService = securityAuditService;
        this.jwtKeyProvider = jwtKeyProvider;
    }

    @PostMapping("/register")
    public ResponseEntity<ApiResponse<MeResponse>> register(
            @Valid @RequestBody RegisterRequest request, HttpServletRequest httpRequest) {
        MeResponse me = authService.register(request, ClientIpResolver.resolve(httpRequest),
                httpRequest.getHeader("User-Agent"));
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(me));
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<AuthTokensResponse>> login(
            @Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        AuthService.LoginResult result = authService.login(request, ClientIpResolver.resolve(httpRequest),
                httpRequest.getHeader("User-Agent"));
        AuthTokensResponse tokens = new AuthTokensResponse(
                result.accessToken(), result.tokenType(), result.expiresIn());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookieFactory.issueHeader(result.rawRefreshToken()))
                .body(ApiResponse.ok(tokens));
    }

    @PostMapping("/refresh")
    public ResponseEntity<ApiResponse<AuthTokensResponse>> refresh(HttpServletRequest httpRequest) {
        String ip = ClientIpResolver.resolve(httpRequest);
        rateLimitService.checkAndIncrementRefresh(ip);
        if (!sameOriginGuard.isAllowed(httpRequest)) {
            securityAuditService.recordRefreshDenied("origin_mismatch", null);
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        Optional<String> rawRefresh = RefreshCookieResolver.resolve(httpRequest, cookieFactory);
        AuthService.RefreshResult result = authService.refresh(rawRefresh.orElse(null), ip,
                httpRequest.getHeader("User-Agent"));
        AuthTokensResponse tokens = new AuthTokensResponse(
                result.accessToken(), result.tokenType(), result.expiresIn());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookieFactory.issueHeader(result.rawRefreshToken()))
                .body(ApiResponse.ok(tokens));
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Map<String, Object>>> logout(
            @AuthenticationPrincipal AuthenticatedUser principal, HttpServletRequest httpRequest) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        if (!sameOriginGuard.isAllowed(httpRequest)) {
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("reason", "origin_mismatch");
            securityAuditService.recordGlobalIndependent("AUTH_LOGOUT_DENIED", "USER",
                    principal.userId(), "AUTH", UuidV7.nextString(), null, after);
            throw new ApiException(ErrorCode.FORBIDDEN, ErrorCode.FORBIDDEN.description());
        }
        Optional<String> rawRefresh = RefreshCookieResolver.resolve(httpRequest, cookieFactory);
        authService.logout(principal.userId(), rawRefresh.orElse(null));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookieFactory.clearHeader())
                .body(ApiResponse.ok(Map.of()));
    }

    @GetMapping("/me")
    public ResponseEntity<ApiResponse<MeResponse>> me(
            @AuthenticationPrincipal AuthenticatedUser principal) {
        if (principal == null) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(authService.me(principal.userId())));
    }

    @GetMapping("/jwks")
    public ResponseEntity<ApiResponse<Map<String, Object>>> jwks() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("keys", List.of(jwtKeyProvider.publicJwk()));
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ofSeconds(300)).cachePublic())
                .body(ApiResponse.ok(body));
    }
}
