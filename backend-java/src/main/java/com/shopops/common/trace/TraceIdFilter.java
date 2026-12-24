package com.shopops.common.trace;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Ensures every request has validated/generated trace and request ids, propagates them through
 * response headers and SLF4J MDC, and clears the thread-local context afterwards.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {
    public static final String TRACE_ID_HEADER = "X-Trace-Id";
    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    public static final String MDC_TRACE_ID = "trace_id";
    public static final String MDC_REQUEST_ID = "request_id";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        TraceContext context = TraceContext.fromHeaders(
                request.getHeader(TRACE_ID_HEADER), request.getHeader(REQUEST_ID_HEADER));
        TraceContextHolder.set(context);
        MDC.put(MDC_TRACE_ID, context.traceId());
        MDC.put(MDC_REQUEST_ID, context.requestId());
        response.setHeader(TRACE_ID_HEADER, context.traceId());
        response.setHeader(REQUEST_ID_HEADER, context.requestId());
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_TRACE_ID);
            MDC.remove(MDC_REQUEST_ID);
            TraceContextHolder.clear();
        }
    }
}
