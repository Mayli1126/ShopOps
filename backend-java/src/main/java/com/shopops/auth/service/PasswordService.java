package com.shopops.auth.service;

import com.shopops.common.config.AuthProperties;
import com.shopops.common.id.UuidV7;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * BCrypt cost >= 12 password hashing plus a dummy hash check to reduce username enumeration timing
 * differences. Never logs raw passwords or hashes.
 */
@Service
public class PasswordService {
    private final BCryptPasswordEncoder encoder;
    private final String dummyHash;

    public PasswordService(AuthProperties properties) {
        int cost = properties.getBcryptCost();
        if (cost < 12) {
            throw new IllegalStateException("shopops.auth.bcrypt-cost must be >= 12");
        }
        this.encoder = new BCryptPasswordEncoder(cost);
        this.dummyHash = encoder.encode("dummy-" + UuidV7.nextString());
    }

    public String hash(String rawPassword) {
        return encoder.encode(rawPassword);
    }

    public boolean matches(String rawPassword, String passwordHash) {
        if (rawPassword == null || passwordHash == null) {
            return false;
        }
        return encoder.matches(rawPassword, passwordHash);
    }

    public void dummyMatches(String rawPassword) {
        encoder.matches(rawPassword == null ? "" : rawPassword, dummyHash);
    }
}
