package com.shopops.common.logging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogSanitizerTest {
    @Test
    void masksTokensSecretsPhonesAndEmailsInLogMessages() {
        String raw = "Authorization: Bearer abc.def.ghi password=SuperSecret 13800138000 "
                + "alice@example.com eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.signature";
        String sanitized = LogSanitizer.sanitizeMessage(raw);
        assertFalse(sanitized.contains("abc.def.ghi"));
        assertFalse(sanitized.contains("SuperSecret"));
        assertFalse(sanitized.contains("13800138000"));
        assertFalse(sanitized.contains("alice@example.com"));
        assertFalse(sanitized.contains("eyJhbGciOiJIUzI1NiJ9"));
        assertTrue(sanitized.contains("password=***"));
        assertTrue(sanitized.contains("138****8000"));
        assertTrue(sanitized.contains("a***@example.com"));
    }
}
