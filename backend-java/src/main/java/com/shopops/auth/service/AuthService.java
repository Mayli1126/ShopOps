package com.shopops.auth.service;

import com.shopops.auth.dto.LoginRequest;
import com.shopops.auth.dto.MeResponse;
import com.shopops.auth.dto.RegisterRequest;
import com.shopops.auth.dto.StoreMembershipView;
import com.shopops.auth.dto.UserView;
import com.shopops.auth.rate.AuthRateLimitService;
import com.shopops.auth.repository.AuthSessionRepository;
import com.shopops.auth.repository.AuthSessionRow;
import com.shopops.auth.repository.UserRepository;
import com.shopops.auth.repository.UserRow;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.security.JwtService;
import com.shopops.store.repository.StoreMemberRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class AuthService {
    private final UserRepository userRepository;
    private final AuthSessionRepository sessionRepository;
    private final StoreMemberRepository storeMemberRepository;
    private final PasswordService passwordService;
    private final RefreshTokenService refreshTokenService;
    private final JwtService jwtService;
    private final AuthRateLimitService rateLimitService;
    private final SecurityAuditService securityAuditService;

    public AuthService(UserRepository userRepository,
                       AuthSessionRepository sessionRepository,
                       StoreMemberRepository storeMemberRepository,
                       PasswordService passwordService,
                       RefreshTokenService refreshTokenService,
                       JwtService jwtService,
                       AuthRateLimitService rateLimitService,
                       SecurityAuditService securityAuditService) {
        this.userRepository = userRepository;
        this.sessionRepository = sessionRepository;
        this.storeMemberRepository = storeMemberRepository;
        this.passwordService = passwordService;
        this.refreshTokenService = refreshTokenService;
        this.jwtService = jwtService;
        this.rateLimitService = rateLimitService;
        this.securityAuditService = securityAuditService;
    }

    @Transactional
    public MeResponse register(RegisterRequest request, String ip, String userAgent) {
        rateLimitService.checkAndIncrementRegister(ip);
        String username = request.username().trim();
        validateRegister(username, request.password(), request.nickname());
        String nickname = request.nickname() == null || request.nickname().isBlank()
                ? null : request.nickname().trim();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String userId = UuidV7.nextString();
        String passwordHash = passwordService.hash(request.password());
        try {
            userRepository.insert(userId, username, passwordHash, nickname, now);
        } catch (DuplicateKeyException ex) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "用户名已存在",
                    Map.of("field", "username", "reason", "duplicate"));
        }
        UserRow user = new UserRow(userId, username, passwordHash, nickname, "ACTIVE", "NONE",
                null, now, now);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("user_id", userId);
        after.put("username", username);
        after.put("platform_role", "NONE");
        securityAuditService.recordGlobal("AUTH_REGISTER", "USER", userId, "AUTH", userId,
                null, after);
        return new MeResponse(toUserView(user), List.of());
    }

    public LoginResult login(LoginRequest request, String ip, String userAgent) {
        String username = request.username() == null ? "" : request.username().trim();
        rateLimitService.checkLoginAllowed(username, ip);
        Optional<UserRow> maybeUser = userRepository.findByUsername(username);
        if (maybeUser.isEmpty()) {
            passwordService.dummyMatches(request.password());
            failLogin(username, ip, "unknown_user");
        }
        UserRow user = maybeUser.get();
        boolean passwordMatches = passwordService.matches(request.password(), user.passwordHash());
        if (!passwordMatches) {
            failLogin(username, ip, "wrong_password");
        }
        if (!user.isActive()) {
            failLogin(username, ip, "inactive_user");
        }
        rateLimitService.resetLoginUsername(username);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String rawRefresh = refreshTokenService.generateRawToken();
        String sessionId = UuidV7.nextString();
        sessionRepository.insert(sessionId, user.id(), refreshTokenService.hash(rawRefresh),
                refreshTokenService.expiry(now), truncate(userAgent, 512), truncate(ip, 64), now);
        String accessToken = jwtService.issueAccessToken(user.id(), user.platformRole());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("session_id", sessionId);
        securityAuditService.recordGlobal("AUTH_LOGIN_SUCCESS", "USER", user.id(), "AUTH", sessionId,
                null, after);
        return new LoginResult(accessToken, "Bearer", jwtService.accessTokenTtlSeconds(),
                rawRefresh, sessionId, user.id());
    }

    @Transactional
    public RefreshResult refresh(String rawRefreshToken, String ip, String userAgent) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            securityAuditService.recordRefreshDenied("missing_cookie", null);
            throw unauthorized();
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String tokenHash = refreshTokenService.hash(rawRefreshToken);
        Optional<AuthSessionRow> maybeSession = sessionRepository.findByHash(tokenHash);
        if (maybeSession.isEmpty()) {
            securityAuditService.recordRefreshDenied("unknown_token", null);
            throw unauthorized();
        }
        AuthSessionRow session = maybeSession.get();
        if (session.revokedAt() != null) {
            securityAuditService.recordRefreshDenied("revoked_token", session.id());
            throw unauthorized();
        }
        if (!session.isActive(now)) {
            securityAuditService.recordRefreshDenied("expired_token", session.id());
            throw unauthorized();
        }
        Optional<UserRow> maybeUser = userRepository.findById(session.userId());
        if (maybeUser.isEmpty() || !maybeUser.get().isActive()) {
            securityAuditService.recordRefreshDenied("inactive_user", session.id());
            throw unauthorized();
        }
        UserRow user = maybeUser.get();
        int revoked = sessionRepository.revokeActiveByHash(tokenHash, now);
        if (revoked != 1) {
            securityAuditService.recordRefreshDenied("concurrent_or_reuse", session.id());
            throw unauthorized();
        }
        String newRawRefresh = refreshTokenService.generateRawToken();
        String newSessionId = UuidV7.nextString();
        sessionRepository.insert(newSessionId, user.id(), refreshTokenService.hash(newRawRefresh),
                refreshTokenService.expiry(now), truncate(userAgent, 512), truncate(ip, 64), now);
        String accessToken = jwtService.issueAccessToken(user.id(), user.platformRole());
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("session_id", session.id());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("session_id", newSessionId);
        after.put("rotated", true);
        securityAuditService.recordGlobal("AUTH_REFRESH_ROTATED", "USER", user.id(), "AUTH",
                newSessionId, before, after);
        return new RefreshResult(accessToken, "Bearer", jwtService.accessTokenTtlSeconds(),
                newRawRefresh, newSessionId);
    }

    @Transactional
    public void logout(String userId, String rawRefreshToken) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        boolean revoked = false;
        String bizId = UuidV7.nextString();
        if (rawRefreshToken != null && !rawRefreshToken.isBlank()) {
            Optional<AuthSessionRow> session =
                    sessionRepository.findByHash(refreshTokenService.hash(rawRefreshToken));
            if (session.isPresent() && userId != null && userId.equals(session.get().userId())) {
                bizId = session.get().id();
                revoked = sessionRepository.revokeActiveByIdForUser(session.get().id(), userId, now) == 1;
            }
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("session_revoked", revoked);
        securityAuditService.recordGlobal("AUTH_LOGOUT", "USER", userId, "AUTH", bizId,
                null, after);
    }

    public MeResponse me(String userId) {
        UserRow user = userRepository.findById(userId)
                .filter(UserRow::isActive)
                .orElseThrow(AuthService::unauthorized);
        List<StoreMembershipView> stores = user.isPlatformAdmin()
                ? List.of()
                : storeMemberRepository.listActiveMembershipsForUser(userId).stream()
                .map(membership -> new StoreMembershipView(
                        membership.storeId(), membership.storeName(), membership.role()))
                .toList();
        return new MeResponse(toUserView(user), stores);
    }

    private void failLogin(String username, String ip, String reason) {
        rateLimitService.recordLoginFailure(username, ip);
        securityAuditService.recordLoginFailed(SecurityAuditService.maskUsername(username), reason);
        throw new ApiException(ErrorCode.UNAUTHORIZED, "用户名或密码错误");
    }

    private static void validateRegister(String username, String password, String nickname) {
        if (username == null || username.length() < 3 || username.length() > 64
                || !username.matches("^[A-Za-z0-9_.-]+$")) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "用户名格式不合法",
                    Map.of("field", "username"));
        }
        if (password == null || password.length() < 8
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "密码长度须为 8-72 个字节",
                    Map.of("field", "password"));
        }
        if (nickname != null && nickname.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "昵称过长",
                    Map.of("field", "nickname"));
        }
    }

    private static UserView toUserView(UserRow user) {
        return new UserView(user.id(), user.username(), user.nickname(), user.platformRole());
    }

    private static ApiException unauthorized() {
        return new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    public record LoginResult(String accessToken, String tokenType, long expiresIn,
                              String rawRefreshToken, String sessionId, String userId) {
    }

    public record RefreshResult(String accessToken, String tokenType, long expiresIn,
                                String rawRefreshToken, String sessionId) {
    }
}
