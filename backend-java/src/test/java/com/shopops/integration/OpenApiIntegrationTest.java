package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenApiIntegrationTest extends AbstractIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void apiDocsAreAccessibleWithContractMetadataAndHealthPath() {
        ResponseEntity<JsonNode> response = restTemplate.getForEntity(
                "http://localhost:" + port + "/v3/api-docs", JsonNode.class);
        assertEquals(200, response.getStatusCode().value());
        JsonNode body = response.getBody();
        assertNotNull(body);
        assertEquals("ShopOps Java API", body.path("info").path("title").asText());
        assertEquals("2.1", body.path("info").path("version").asText());
        assertTrue(body.path("paths").has("/api/ops/health"));
    }
}
