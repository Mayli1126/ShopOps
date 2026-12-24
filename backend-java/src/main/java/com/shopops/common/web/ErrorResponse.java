package com.shopops.common.web;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.trace.TraceContext;
import com.shopops.common.trace.TraceContextHolder;

import java.util.Map;

/**
 * Unified error envelope (implementation doc §1.5). Never includes stack traces.
 */
public record ErrorResponse(
        String code,
        String message,
        Map<String, Object> details,
        @JsonProperty("trace_id") String traceId,
        @JsonProperty("request_id") String requestId) {

    public static ErrorResponse of(ErrorCode errorCode, String message, Map<String, Object> details) {
        TraceContext context = TraceContextHolder.currentOrGenerated();
        String safeMessage = (message == null || message.isBlank()) ? errorCode.description() : message;
        Map<String, Object> safeDetails = details == null ? Map.of() : details;
        return new ErrorResponse(errorCode.code(), safeMessage, safeDetails,
                context.traceId(), context.requestId());
    }
}
