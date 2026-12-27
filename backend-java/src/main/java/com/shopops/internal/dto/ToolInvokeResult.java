package com.shopops.internal.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.LinkedHashMap;
import java.util.Map;

public record ToolInvokeResult(
        String status,
        Map<String, Object> data,
        @JsonProperty("error_code") String errorCode,
        @JsonProperty("approval_id") String approvalId,
        String message) {

    public static ToolInvokeResult ok(Object data, String message) {
        return new ToolInvokeResult("OK", toMap(data), null, null,
                message == null ? "" : message);
    }

    public static ToolInvokeResult waiting(String approvalId, String message, Map<String, Object> data) {
        return new ToolInvokeResult("WAITING_HUMAN", data == null ? new LinkedHashMap<>() : data,
                null, approvalId, message == null ? "WAITING_HUMAN" : message);
    }

    public static ToolInvokeResult rejected(String errorCode, String message) {
        return new ToolInvokeResult("REJECTED", new LinkedHashMap<>(), errorCode, null,
                message == null ? "REJECTED" : message);
    }

    public static ToolInvokeResult failed(String errorCode, String message) {
        return new ToolInvokeResult("FAILED", new LinkedHashMap<>(), errorCode, null,
                message == null ? "FAILED" : message);
    }

    private static Map<String, Object> toMap(Object data) {
        if (data == null) {
            return new LinkedHashMap<>();
        }
        if (data instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return result;
        }
        throw new IllegalArgumentException("Tool data must be an object");
    }
}
