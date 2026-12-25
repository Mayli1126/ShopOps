package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.support.AuthTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpsStoreAccessIntegrationTest extends AuthTestBase {

    @Test
    void xStoreIdIsValidatedLiveForEveryOpsRequest() {
        RegisteredUser owner = register("opsowner", PASSWORD);
        Session ownerSession = login(owner.username(), PASSWORD);
        String storeId = createStore(ownerSession.accessToken(), "Ops Store");
        RegisteredUser ops = register("opsmember", PASSWORD);
        Session opsSession = login(ops.username(), PASSWORD);
        assertEquals(201, addMember(ownerSession.accessToken(), storeId, ops.id(), "OPS")
                .getStatusCode().value());

        ResponseEntity<JsonNode> missingHeader = TestHttpSupport.get(restTemplate, url("/api/ops/__probe"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), opsSession.accessToken(), null, null));
        assertEquals(403, missingHeader.getStatusCode().value());
        assertEquals("FORBIDDEN", missingHeader.getBody().path("code").asText());

        ResponseEntity<JsonNode> invalidHeader = TestHttpSupport.get(restTemplate, url("/api/ops/__probe"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), opsSession.accessToken(), null, "not-a-uuid"));
        assertEquals(403, invalidHeader.getStatusCode().value());
        assertEquals("FORBIDDEN", invalidHeader.getBody().path("code").asText());

        ResponseEntity<JsonNode> valid = TestHttpSupport.get(restTemplate, url("/api/ops/__probe"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), opsSession.accessToken(), null, storeId));
        assertEquals(200, valid.getStatusCode().value(), String.valueOf(valid.getBody()));
        assertEquals(storeId, valid.getBody().path("data").path("store_id").asText());
        assertEquals(ops.id(), valid.getBody().path("data").path("user_id").asText());
        assertEquals("OPS", valid.getBody().path("data").path("role").asText());

        RegisteredUser outsider = register("outsider", PASSWORD);
        Session outsiderSession = login(outsider.username(), PASSWORD);
        ResponseEntity<JsonNode> crossStore = TestHttpSupport.get(restTemplate, url("/api/ops/__probe"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), outsiderSession.accessToken(), null, storeId));
        assertEquals(403, crossStore.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", crossStore.getBody().path("code").asText());
        assertFalse(crossStore.getBody().toString().contains("Ops Store"));
        assertTrue(countAudit("CROSS_STORE_ACCESS_DENIED") >= 1);
        Integer auditRows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE action = 'CROSS_STORE_ACCESS_DENIED' "
                        + "AND store_id = ? AND actor_id = ?", Integer.class, storeId, outsider.id());
        assertTrue(auditRows != null && auditRows >= 1);

        ResponseEntity<JsonNode> nonexistent = TestHttpSupport.get(restTemplate, url("/api/ops/__probe"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), outsiderSession.accessToken(), null,
                        UUID.randomUUID().toString()));
        assertEquals(403, nonexistent.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", nonexistent.getBody().path("code").asText());

        ResponseEntity<JsonNode> anonymous = TestHttpSupport.get(restTemplate, url("/api/ops/__probe"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, storeId));
        assertEquals(401, anonymous.getStatusCode().value());
        assertEquals("UNAUTHORIZED", anonymous.getBody().path("code").asText());
    }

    @Test
    void platformAdminCannotUseStoreOpsButCanReachPlatformSimulatorScope() {
        RegisteredUser owner = register("simowner", PASSWORD);
        Session ownerSession = login(owner.username(), PASSWORD);
        String storeId = createStore(ownerSession.accessToken(), "Sim Store");
        PlatformUser admin = insertPlatformAdmin();
        Session adminSession = login(admin.username(), admin.password());

        ResponseEntity<JsonNode> adminOps = TestHttpSupport.get(restTemplate, url("/api/ops/__probe"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), adminSession.accessToken(), null, storeId));
        assertEquals(403, adminOps.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", adminOps.getBody().path("code").asText());

        ResponseEntity<JsonNode> adminSimulator = TestHttpSupport.post(restTemplate,
                url("/api/ops/simulator/does-not-exist"), TestHttpSupport.map(),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), adminSession.accessToken(), null, null));
        assertTrue(adminSimulator.getStatusCode().value() == 404 || adminSimulator.getStatusCode().value() == 403,
                "unexpected simulator status: " + adminSimulator.getStatusCode().value());
        assertEquals(404, adminSimulator.getStatusCode().value());

        ResponseEntity<JsonNode> userSimulator = TestHttpSupport.post(restTemplate,
                url("/api/ops/simulator/does-not-exist"), TestHttpSupport.map(),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), ownerSession.accessToken(), null, null));
        assertEquals(403, userSimulator.getStatusCode().value());
        assertEquals("FORBIDDEN", userSimulator.getBody().path("code").asText());
    }
}
