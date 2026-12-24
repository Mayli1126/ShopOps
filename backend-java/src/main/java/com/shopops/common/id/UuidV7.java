package com.shopops.common.id;

import java.security.SecureRandom;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Generates UUIDv7 identifiers (48-bit Unix epoch milliseconds + version/variant + random bits)
 * as required by implementation doc §1.1.
 */
public final class UuidV7 {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final AtomicLong LAST_MILLIS = new AtomicLong();

    private UuidV7() {
    }

    public static UUID next() {
        long now = System.currentTimeMillis();
        long millis = LAST_MILLIS.updateAndGet(previous -> Math.max(now, previous));
        byte[] randomBytes = new byte[8];
        RANDOM.nextBytes(randomBytes);

        long msb = (millis & 0xFFFF_FFFF_FFFFL) << 16;
        msb |= 0x7000L;
        msb |= ((long) (randomBytes[0] & 0x0F)) << 8;
        msb |= randomBytes[1] & 0xFFL;

        long lsb = 0L;
        for (int i = 2; i < 8; i++) {
            lsb = (lsb << 8) | (randomBytes[i] & 0xFFL);
        }
        lsb &= 0x3FFF_FFFF_FFFF_FFFFL;
        lsb |= 0x8000_0000_0000_0000L;
        return new UUID(msb, lsb);
    }

    public static String nextString() {
        return next().toString();
    }
}
