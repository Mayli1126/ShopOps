package com.shopops.common.trace;

import java.util.Optional;

public final class TraceContextHolder {
    private static final ThreadLocal<TraceContext> HOLDER = new ThreadLocal<>();

    private TraceContextHolder() {
    }

    public static void set(TraceContext context) {
        HOLDER.set(context);
    }

    public static Optional<TraceContext> current() {
        return Optional.ofNullable(HOLDER.get());
    }

    public static TraceContext currentOrGenerated() {
        return current().orElseGet(TraceContext::generate);
    }

    public static void clear() {
        HOLDER.remove();
    }
}
