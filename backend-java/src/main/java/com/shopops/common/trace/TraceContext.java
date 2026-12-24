package com.shopops.common.trace;

import com.shopops.common.id.UuidV7;

import java.util.regex.Pattern;

public record TraceContext(String traceId, String requestId) {
    public static final Pattern VALID_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    public static String normalizeOrGenerate(String candidate) {
        if (candidate != null && VALID_ID.matcher(candidate).matches()) {
            return candidate;
        }
        return UuidV7.nextString();
    }

    public static TraceContext fromHeaders(String traceHeader, String requestHeader) {
        return new TraceContext(normalizeOrGenerate(traceHeader), normalizeOrGenerate(requestHeader));
    }

    public static TraceContext generate() {
        return new TraceContext(UuidV7.nextString(), UuidV7.nextString());
    }
}
