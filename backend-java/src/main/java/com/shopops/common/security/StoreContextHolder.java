package com.shopops.common.security;

/** Thread-local store context; always cleared in StoreAccessInterceptor.afterCompletion. */
public final class StoreContextHolder {
    private static final ThreadLocal<StoreContext> CURRENT = new ThreadLocal<>();

    private StoreContextHolder() {
    }

    public static void set(StoreContext context) {
        CURRENT.set(context);
    }

    public static StoreContext get() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
