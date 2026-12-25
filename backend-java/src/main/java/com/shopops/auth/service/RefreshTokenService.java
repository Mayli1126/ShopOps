package com.shopops.auth.service;

import com.shopops.common.config.AuthProperties;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 256-bit opaque refresh tokens. Only the SHA-256 hex hash is persisted; raw tokens are returned
 * solely to the HTTP cookie writer and are never logged.
 */
@Service
public class RefreshTokenService {
    private static final int TOKEN_BYTES = 32;
    private static final Base64.Encoder B64URL = Base64.getUrlEncoder().withoutPadding();
    private static final HexFormat HEX = HexFormat.of();

    private final SecureRandom secureRandom = new SecureRandom();
    private final AuthProperties properties;

    public RefreshTokenService(AuthProperties properties) {
        this.properties = properties;
    }

    public String generateRawToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        secureRandom.nextBytes(bytes);
        return B64URL.encodeToString(bytes);
    }

    public String hash(String rawToken) {
        if (rawToken == null) {
            return "";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HEX.formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    public LocalDateTime expiry(LocalDateTime now) {
        int days = properties.getRefreshTokenTtlDays();
        if (days <= 0) {
            throw new IllegalStateException("shopops.auth.refresh-token-ttl-days must be > 0");
        }
        return now.plusDays(days);
    }

    public int ttlDays() {
        return properties.getRefreshTokenTtlDays();
    }
}
