package com.shopops.common.web;

import com.fasterxml.jackson.annotation.JsonProperty;

import com.shopops.common.trace.TraceContext;
import com.shopops.common.trace.TraceContextHolder;

/**
 * Unified success envelope (implementation doc §1.5). JSON uses snake_case for trace_id/request_id.
 */
public record ApiResponse<T>(
        String code,
        String message,
        T data,
        @JsonProperty("trace_id") String traceId,
        @JsonProperty("request_id") String requestId) {
    public static final String OK_CODE = "OK";
    public static final String OK_MESSAGE = "success";

    public static <T> ApiResponse<T> ok(T data) {
        TraceContext context = TraceContextHolder.currentOrGenerated();
        return new ApiResponse<>(OK_CODE, OK_MESSAGE, data, context.traceId(), context.requestId());
    }
}
