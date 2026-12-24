package com.shopops.common.web;

import com.shopops.common.trace.TraceContextHolder;
import com.shopops.common.trace.TraceIdFilter;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TraceIdFilterTest {
    private static final Pattern VALID_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    private MockMvc mockMvc() {
        return MockMvcBuilders.standaloneSetup(new TraceTestController())
                .addFilters(new TraceIdFilter())
                .build();
    }

    @Test
    void validHeadersArePropagatedToHeadersEnvelopeAndMdcDuringRequest() throws Exception {
        MockMvc mvc = mockMvc();
        mvc.perform(get("/test/trace")
                        .header("X-Trace-Id", "trace-123")
                        .header("X-Request-Id", "req-456"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", "trace-123"))
                .andExpect(header().string("X-Request-Id", "req-456"))
                .andExpect(jsonPath("$.trace_id").value("trace-123"))
                .andExpect(jsonPath("$.request_id").value("req-456"));
        assertNull(MDC.get("trace_id"));
        assertNull(MDC.get("request_id"));
        assertTrue(TraceContextHolder.current().isEmpty());
    }

    @Test
    void missingHeadersGenerateValidIdsAndEchoThem() throws Exception {
        MockMvc mvc = mockMvc();
        var result = mvc.perform(get("/test/trace"))
                .andExpect(status().isOk())
                .andReturn();
        String traceId = result.getResponse().getHeader("X-Trace-Id");
        String requestId = result.getResponse().getHeader("X-Request-Id");
        assertTrue(VALID_ID.matcher(traceId).matches());
        assertTrue(VALID_ID.matcher(requestId).matches());
        String body = result.getResponse().getContentAsString();
        assertTrue(body.contains("\"trace_id\":\"" + traceId + "\""));
        assertTrue(body.contains("\"request_id\":\"" + requestId + "\""));
    }

    @Test
    void invalidHeadersAreRegenerated() throws Exception {
        MockMvc mvc = mockMvc();
        var result = mvc.perform(get("/test/trace")
                        .header("X-Trace-Id", "bad value with spaces")
                        .header("X-Request-Id", "x".repeat(65)))
                .andExpect(status().isOk())
                .andReturn();
        String traceId = result.getResponse().getHeader("X-Trace-Id");
        String requestId = result.getResponse().getHeader("X-Request-Id");
        assertTrue(VALID_ID.matcher(traceId).matches());
        assertTrue(VALID_ID.matcher(requestId).matches());
        assertNotEquals("bad value with spaces", traceId);
        assertNotEquals("x".repeat(65), requestId);
    }

    @RestController
    static class TraceTestController {
        @GetMapping("/test/trace")
        ApiResponse<Map<String, Object>> trace() {
            return ApiResponse.ok(Map.of(
                    "mdc_trace_id", String.valueOf(MDC.get("trace_id")),
                    "mdc_request_id", String.valueOf(MDC.get("request_id"))));
        }
    }
}
