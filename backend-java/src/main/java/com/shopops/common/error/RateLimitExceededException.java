package com.shopops.common.error;

import java.util.Map;

/**
 * RATE_LIMITED error carrying Retry-After seconds. Failure is fail-closed in both Redis and
 * in-memory fallback modes.
 */
public class RateLimitExceededException extends ApiException {
    private final long retryAfterSeconds;

    public RateLimitExceededException(long retryAfterSeconds) {
        super(ErrorCode.RATE_LIMITED, ErrorCode.RATE_LIMITED.description(),
                Map.of("retry_after_seconds", Math.max(1L, retryAfterSeconds)));
        this.retryAfterSeconds = Math.max(1L, retryAfterSeconds);
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
