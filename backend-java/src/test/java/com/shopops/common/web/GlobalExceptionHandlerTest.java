package com.shopops.common.web;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.error.GlobalExceptionHandler;
import com.shopops.common.trace.TraceIdFilter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.stream.Collectors;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        mockMvc = MockMvcBuilders.standaloneSetup(new TestErrorController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .build();
    }

    @Test
    void apiExceptionUsesStableCodeStatusDetailsAndEnvelope() throws Exception {
        mockMvc.perform(post("/test/api-error"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVENTORY_INSUFFICIENT"))
                .andExpect(jsonPath("$.message").value("库存不足"))
                .andExpect(jsonPath("$.details.sku_id").value("SKU-1"))
                .andExpect(jsonPath("$.trace_id").isNotEmpty())
                .andExpect(jsonPath("$.request_id").isNotEmpty());
    }

    @Test
    void validationErrorReturnsFieldDetailsWithoutStack() throws Exception {
        mockMvc.perform(post("/test/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\",\"quantity\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.errors[0].field").exists())
                .andExpect(jsonPath("$.details.errors[0].message").exists())
                .andExpect(content().string(not(containsString("Exception"))))
                .andExpect(content().string(not(containsString("at com.shopops"))));
    }

    @Test
    void unexpectedErrorReturnsInternalErrorWithoutLeakingCause() throws Exception {
        mockMvc.perform(post("/test/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.details").isMap())
                .andExpect(content().string(not(containsString("secret-stack-detail"))))
                .andExpect(content().string(not(containsString("IllegalStateException"))));
    }

    @Test
    void unexpectedErrorLogCarriesTraceMdcAndMasksSecretsAndPii() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper()
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        MockMvc tracedMvc = MockMvcBuilders.standaloneSetup(new TestErrorController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .addFilters(new TraceIdFilter())
                .build();
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            tracedMvc.perform(post("/test/boom-sensitive")
                            .header("X-Trace-Id", "trace-log-001")
                            .header("X-Request-Id", "req-log-001"))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.trace_id").value("trace-log-001"))
                    .andExpect(jsonPath("$.request_id").value("req-log-001"))
                    .andExpect(content().string(not(containsString("Bearer token-abc"))))
                    .andExpect(content().string(not(containsString("p@ss-secret"))))
                    .andExpect(content().string(not(containsString("13800138000"))));
            var event = appender.list.stream()
                    .filter(item -> item.getMDCPropertyMap().get("trace_id") != null
                            && item.getMDCPropertyMap().get("trace_id").equals("trace-log-001"))
                    .reduce((first, second) -> second)
                    .orElseThrow(() -> new AssertionError("missing trace-correlated error log"));
            assertEquals("req-log-001", event.getMDCPropertyMap().get("request_id"));
            String message = event.getFormattedMessage();
            assertFalse(message.contains("token-abc"));
            assertFalse(message.contains("p@ss-secret"));
            assertFalse(message.contains("13800138000"));
            assertTrue(appender.list.stream().map(ILoggingEvent::getFormattedMessage)
                    .collect(Collectors.joining("\n")).contains("Authorization"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @RestController
    static class TestErrorController {
        @PostMapping("/test/api-error")
        String apiError() {
            throw new ApiException(ErrorCode.INVENTORY_INSUFFICIENT, "库存不足", Map.of("sku_id", "SKU-1"));
        }

        @PostMapping("/test/validate")
        String validate(@Valid @RequestBody TestRequest request) {
            return request.name();
        }

        @PostMapping("/test/boom")
        String boom() {
            throw new IllegalStateException("secret-stack-detail");
        }

        @PostMapping("/test/boom-sensitive")
        String boomSensitive() {
            throw new IllegalStateException("Authorization: Bearer token-abc password=p@ss-secret "
                    + "phone=13800138000");
        }
    }

    record TestRequest(@NotBlank String name, @Min(1) int quantity) {
    }
}
