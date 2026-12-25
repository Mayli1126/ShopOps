package com.shopops.seed;

import com.shopops.seed.password.SeedPasswordHasher;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SeedPasswordHasherTest {
    @Test
    void hashesWithBcryptCost12AndUniqueSalts() {
        SeedPasswordHasher hasher = new SeedPasswordHasher();
        String raw = "test-only-password-123";
        String first = hasher.hash(raw, 12);
        String second = hasher.hash(raw, 12);
        assertTrue(first.startsWith("$2a$12$") || first.startsWith("$2b$12$"));
        assertNotEquals(first, second);
        assertNotEquals(raw, first);
        assertTrue(hasher.matches(raw, first));
        assertTrue(hasher.matches(raw, second));
        assertFalse(hasher.matches("wrong-password", first));
    }
}
