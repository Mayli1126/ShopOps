package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HealthEndpointIntegrationTest extends AbstractIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    @Test
    void actuatorHealthIsUp() {
        ResponseEntity<JsonNode> response = restTemplate.getForEntity(url("/actuator/health"), JsonNode.class);
        assertEquals(200, response.getStatusCode().value());
        assertEquals("UP", response.getBody().path("status").asText());
    }

    @Test
    void opsHealthReturnsUnifiedEnvelopeWithTraceHeadersAndSecurityHeaders() {
        ResponseEntity<JsonNode> response = restTemplate.getForEntity(url("/api/ops/health"), JsonNode.class);
        assertEquals(200, response.getStatusCode().value());
        JsonNode body = response.getBody();
        assertNotNull(body);
        assertEquals("OK", body.path("code").asText());
        assertEquals("success", body.path("message").asText());
        assertEquals("UP", body.path("data").path("status").asText());
        assertEquals("backend-java", body.path("data").path("service").asText());
        assertFalse(body.path("trace_id").asText().isBlank());
        assertFalse(body.path("request_id").asText().isBlank());
        assertEquals(body.path("trace_id").asText(), response.getHeaders().getFirst("X-Trace-Id"));
        assertEquals(body.path("request_id").asText(), response.getHeaders().getFirst("X-Request-Id"));

        assertEquals("nosniff", response.getHeaders().getFirst("X-Content-Type-Options"));
        assertEquals("SAMEORIGIN", response.getHeaders().getFirst("X-Frame-Options"));
        assertEquals("strict-origin-when-cross-origin", response.getHeaders().getFirst("Referrer-Policy"));
        assertNotNull(response.getHeaders().getFirst("Permissions-Policy"));
    }

    @Test
    void callerTraceAndRequestIdsArePropagated() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Trace-Id", "trace-test-123");
        headers.set("X-Request-Id", "request-test-456");
        ResponseEntity<JsonNode> response = restTemplate.exchange(
                url("/api/ops/health"), HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        assertEquals(200, response.getStatusCode().value());
        assertEquals("trace-test-123", response.getBody().path("trace_id").asText());
        assertEquals("request-test-456", response.getBody().path("request_id").asText());
        assertEquals("trace-test-123", response.getHeaders().getFirst("X-Trace-Id"));
        assertEquals("request-test-456", response.getHeaders().getFirst("X-Request-Id"));
    }

    @Test
    void unimplementedPathIsDeniedWithErrorEnvelope() {
        ResponseEntity<JsonNode> response = restTemplate.getForEntity(url("/api/ops/does-not-exist"), JsonNode.class);
        int status = response.getStatusCode().value();
        assertTrue(status == 401 || status == 403 || status == 404, "unexpected status: " + status);
        JsonNode body = response.getBody();
        assertNotNull(body);
        assertEquals("UNAUTHORIZED".equals(body.path("code").asText())
                || "FORBIDDEN".equals(body.path("code").asText())
                || "NOT_FOUND".equals(body.path("code").asText()), true);
        assertFalse(body.path("trace_id").asText().isBlank());
        assertFalse(body.path("request_id").asText().isBlank());
    }
}
