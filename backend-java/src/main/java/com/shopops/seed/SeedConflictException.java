package com.shopops.seed;

/**
 * Raised when a stable seed business key is occupied by incompatible existing data.
 */
public class SeedConflictException extends RuntimeException {
    public SeedConflictException(String message) {
        super(message);
    }
}
