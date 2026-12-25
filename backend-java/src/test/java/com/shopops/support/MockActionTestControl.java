package com.shopops.support;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Test-only failure injection for T11 mock ActionHandlers. */
@Component
@Profile("test")
public class MockActionTestControl {
    private final Map<String, AtomicInteger> retryableFailures = new ConcurrentHashMap<>();
    private final Map<String, String> terminalFailures = new ConcurrentHashMap<>();

    public void failNextRetryable(String objectId, int times) {
        retryableFailures.put(objectId, new AtomicInteger(Math.max(1, times)));
    }

    public void failTerminal(String objectId, String errorType) {
        terminalFailures.put(objectId, errorType == null || errorType.isBlank()
                ? "VERSION_CONFLICT" : errorType);
    }

    public boolean consumeRetryableFailure(String objectId) {
        AtomicInteger remaining = retryableFailures.get(objectId);
        if (remaining == null) {
            return false;
        }
        int value = remaining.decrementAndGet();
        if (value < 0) {
            retryableFailures.remove(objectId, remaining);
            return false;
        }
        if (value == 0) {
            retryableFailures.remove(objectId, remaining);
        }
        return true;
    }

    public String terminalFailure(String objectId) {
        return terminalFailures.get(objectId);
    }

    public void reset() {
        retryableFailures.clear();
        terminalFailures.clear();
    }
}
