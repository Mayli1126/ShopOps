package com.shopops.seed;

import java.util.List;

/**
 * Raised when post-seed validation detects invariant violations; the surrounding transaction rolls back.
 */
public class SeedValidationException extends RuntimeException {
    private final List<String> errors;

    public SeedValidationException(List<String> errors) {
        super("Seed validation failed (" + errors.size() + " issue(s)): "
                + String.join("; ", errors.subList(0, Math.min(errors.size(), 5))));
        this.errors = List.copyOf(errors);
    }

    public List<String> getErrors() {
        return errors;
    }
}
