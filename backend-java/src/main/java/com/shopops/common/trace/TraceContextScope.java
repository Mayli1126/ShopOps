package com.shopops.common.trace;

import com.shopops.common.id.UuidV7;
import org.slf4j.MDC;

/**
 * Thread-local trace/request context scope used by HTTP filters, background schedulers and the
 * outbox relay. Opening a scope preserves any outer context and restores it on close so nested
 * synchronous operations can safely reuse or override trace ids.
 */
public final class TraceContextScope implements AutoCloseable {
    private final TraceContext previousContext;
    private final String previousMdcTrace;
    private final String previousMdcRequest;
    private final TraceContext context;

    private TraceContextScope(TraceContext context) {
        if (context == null) {
            throw new IllegalArgumentException("context must not be null");
        }
        this.context = context;
        this.previousContext = TraceContextHolder.current().orElse(null);
        this.previousMdcTrace = MDC.get(TraceIdFilter.MDC_TRACE_ID);
        this.previousMdcRequest = MDC.get(TraceIdFilter.MDC_REQUEST_ID);
        TraceContextHolder.set(context);
        MDC.put(TraceIdFilter.MDC_TRACE_ID, context.traceId());
        MDC.put(TraceIdFilter.MDC_REQUEST_ID, context.requestId());
    }

    public static TraceContextScope open(TraceContext context) {
        return new TraceContextScope(context);
    }

    /** Reuses the current context when present, otherwise generates a background trace. */
    public static TraceContextScope ensure() {
        return ensure("bg");
    }

    /** Reuses the current context when present, otherwise generates a prefixed background trace. */
    public static TraceContextScope ensure(String operation) {
        TraceContext existing = TraceContextHolder.current().orElse(null);
        return open(existing != null ? existing : TraceContext.generate(operation));
    }

    public TraceContext context() {
        return context;
    }

    @Override
    public void close() {
        if (previousContext == null) {
            TraceContextHolder.clear();
        } else {
            TraceContextHolder.set(previousContext);
        }
        restoreMdc(TraceIdFilter.MDC_TRACE_ID, previousMdcTrace);
        restoreMdc(TraceIdFilter.MDC_REQUEST_ID, previousMdcRequest);
    }

    private static void restoreMdc(String key, String value) {
        if (value == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, value);
        }
    }

    /** Opens a scope carrying an existing event trace id (generated fallback when invalid). */
    public static TraceContextScope openWithTrace(String traceId) {
        String safeTrace = traceId == null || traceId.isBlank()
                || !TraceContext.VALID_ID.matcher(traceId).matches()
                ? TraceContext.generate().traceId() : traceId;
        String requestId = TraceContextHolder.current()
                .map(TraceContext::requestId)
                .filter(value -> TraceContext.VALID_ID.matcher(value).matches())
                .orElseGet(UuidV7::nextString);
        return open(new TraceContext(safeTrace, requestId));
    }
}
