package com.shopops.common.error;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * D25 receipt over-quantity rule: HTTP 422 with the stable VALIDATION_ERROR code while the shared
 * ErrorCode enum keeps its contract HTTP status for generic validation failures.
 */
public class UnprocessableValidationException extends RuntimeException {
    private final Map<String, Object> details;

    public UnprocessableValidationException(String message, Map<String, Object> details) {
        super(message == null || message.isBlank() ? ErrorCode.VALIDATION_ERROR.description() : message);
        this.details = details == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(details));
    }

    public Map<String, Object> getDetails() {
        return details;
    }
}
