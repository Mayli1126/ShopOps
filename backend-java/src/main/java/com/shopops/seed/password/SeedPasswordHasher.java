package com.shopops.seed.password;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * BCrypt cost 12 password hashing for seed-created accounts (IMP §2.3.1 / §14.1).
 * Plaintext passwords and hashes are never logged.
 */
@Component
public class SeedPasswordHasher {
    public String hash(String rawPassword, int cost) {
        return new BCryptPasswordEncoder(cost).encode(rawPassword);
    }

    public boolean matches(String rawPassword, String passwordHash) {
        return new BCryptPasswordEncoder().matches(rawPassword, passwordHash);
    }
}
