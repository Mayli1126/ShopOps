package com.shopops.support;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

/** Base for public mall catalog integration tests. */
public abstract class CatalogTestBase extends AbstractIntegrationTest {
    @LocalServerPort
    protected int port;

    @Autowired
    protected TestRestTemplate restTemplate;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    protected CatalogFixtureSupport fixture;

    @BeforeEach
    void setUpFixture() {
        fixture = new CatalogFixtureSupport(jdbcTemplate);
    }

    @AfterEach
    void cleanFixture() {
        if (fixture != null) {
            fixture.cleanup();
        }
    }

    protected String url(String path) {
        return "http://localhost:" + port + path;
    }

    protected ResponseEntity<JsonNode> get(String path) {
        return restTemplate.getForEntity(url(path), JsonNode.class);
    }

    protected ResponseEntity<JsonNode> get(String path, HttpHeaders headers) {
        return restTemplate.exchange(url(path), org.springframework.http.HttpMethod.GET,
                new org.springframework.http.HttpEntity<>(headers), JsonNode.class);
    }

    protected ResponseEntity<String> getRaw(String path) {
        return restTemplate.getForEntity(url(path), String.class);
    }

    protected HttpHeaders headers(String ip, String bearer, String storeId) {
        return TestHttpSupport.headers(ip, bearer, null, storeId);
    }

    protected Map<String, Object> map(Object... kv) {
        return TestHttpSupport.map(kv);
    }
}
