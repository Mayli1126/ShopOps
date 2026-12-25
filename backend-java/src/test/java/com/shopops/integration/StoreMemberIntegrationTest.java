package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.support.AuthTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StoreMemberIntegrationTest extends AuthTestBase {

    @Test
    void storeLifecyclePaginationRoleMergeAndCrossStoreIsolation() {
        RegisteredUser alice = register("alice", PASSWORD);
        Session aliceSession = login(alice.username(), PASSWORD);

        ResponseEntity<JsonNode> created = TestHttpSupport.post(restTemplate, url("/api/stores"),
                TestHttpSupport.map("name", "  Alice Store  "),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), aliceSession.accessToken(), null, null));
        assertEquals(201, created.getStatusCode().value(), String.valueOf(created.getBody()));
        JsonNode store = created.getBody().path("data");
        String storeId = store.path("id").asText();
        assertEquals(alice.id(), store.path("owner_id").asText());
        assertEquals("Alice Store", store.path("name").asText());
        assertEquals("Asia/Shanghai", store.path("timezone").asText());
        assertEquals("ACTIVE", store.path("status").asText());
        assertEquals("REAL", store.path("store_type").asText());
        Map<String, Object> ownerMember = jdbcTemplate.queryForMap(
                "SELECT role, status FROM store_members WHERE store_id = ? AND user_id = ?", storeId, alice.id());
        assertEquals("STORE_ADMIN", ownerMember.get("role"));
        assertEquals("ACTIVE", ownerMember.get("status"));
        assertEquals(1, countAudit("STORE_CREATED"));

        String secondStoreId = createStore(aliceSession.accessToken(), "Second Store");
        ResponseEntity<JsonNode> list = TestHttpSupport.get(restTemplate,
                url("/api/stores?page=1&page_size=1"),
                headers(TestHttpSupport.uniqueIp(), aliceSession.accessToken()));
        assertEquals(200, list.getStatusCode().value(), String.valueOf(list.getBody()));
        assertEquals(1, list.getBody().path("data").path("items").size());
        assertEquals(2, list.getBody().path("data").path("total").asInt());
        assertEquals(1, list.getBody().path("data").path("page").asInt());
        assertEquals(1, list.getBody().path("data").path("page_size").asInt());

        ResponseEntity<JsonNode> me = TestHttpSupport.get(restTemplate, url("/api/auth/me"),
                headers(TestHttpSupport.uniqueIp(), aliceSession.accessToken()));
        assertEquals(2, me.getBody().path("data").path("stores").size());
        assertEquals("STORE_ADMIN", me.getBody().path("data").path("stores").get(0).path("role").asText());
        assertFalse(me.getBody().path("data").path("stores").get(0).path("name").asText().isBlank());
        assertNotNull(UUID.fromString(me.getBody().path("data").path("stores").get(0).path("store_id").asText()));

        ResponseEntity<JsonNode> patched = TestHttpSupport.patch(restTemplate,
                url("/api/stores/" + storeId),
                TestHttpSupport.map("name", "Renamed", "timezone", "Asia/Tokyo"),
                headers(TestHttpSupport.uniqueIp(), aliceSession.accessToken()));
        assertEquals(200, patched.getStatusCode().value(), String.valueOf(patched.getBody()));
        assertEquals("Renamed", patched.getBody().path("data").path("name").asText());
        assertEquals("Asia/Tokyo", patched.getBody().path("data").path("timezone").asText());
        assertEquals(1, countAudit("STORE_UPDATED"));

        ResponseEntity<JsonNode> badTimezone = TestHttpSupport.patch(restTemplate,
                url("/api/stores/" + storeId), TestHttpSupport.map("timezone", "Not/AZone"),
                headers(TestHttpSupport.uniqueIp(), aliceSession.accessToken()));
        assertEquals(400, badTimezone.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", badTimezone.getBody().path("code").asText());

        ResponseEntity<JsonNode> ownerAttempt = TestHttpSupport.patch(restTemplate,
                url("/api/stores/" + storeId), TestHttpSupport.map("owner_id", alice.id()),
                headers(TestHttpSupport.uniqueIp(), aliceSession.accessToken()));
        assertEquals(400, ownerAttempt.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", ownerAttempt.getBody().path("code").asText());

        RegisteredUser bob = register("bob", PASSWORD);
        Session bobSession = login(bob.username(), PASSWORD);
        ResponseEntity<JsonNode> crossGetLater = TestHttpSupport.get(restTemplate,
                url("/api/stores/" + storeId), headers(TestHttpSupport.uniqueIp(), bobSession.accessToken()));
        assertEquals(403, crossGetLater.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", crossGetLater.getBody().path("code").asText());
        assertFalse(crossGetLater.getBody().toString().contains("Renamed"));
        assertTrue(countAudit("CROSS_STORE_ACCESS_DENIED") >= 1);

        ResponseEntity<JsonNode> missing = TestHttpSupport.get(restTemplate,
                url("/api/stores/" + UUID.randomUUID()), headers(TestHttpSupport.uniqueIp(), bobSession.accessToken()));
        assertEquals(403, missing.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", missing.getBody().path("code").asText());

        ResponseEntity<JsonNode> added = addMember(aliceSession.accessToken(), storeId, bob.id(), "OPS");
        assertEquals(201, added.getStatusCode().value(), String.valueOf(added.getBody()));
        ResponseEntity<JsonNode> bobGet = TestHttpSupport.get(restTemplate,
                url("/api/stores/" + storeId), headers(TestHttpSupport.uniqueIp(), bobSession.accessToken()));
        assertEquals(200, bobGet.getStatusCode().value());
        ResponseEntity<JsonNode> bobMembers = TestHttpSupport.get(restTemplate,
                url("/api/stores/" + storeId + "/members"), headers(TestHttpSupport.uniqueIp(), bobSession.accessToken()));
        assertEquals(200, bobMembers.getStatusCode().value());
        assertEquals(2, bobMembers.getBody().path("data").path("total").asInt());
        ResponseEntity<JsonNode> bobPatchStore = TestHttpSupport.patch(restTemplate,
                url("/api/stores/" + storeId), TestHttpSupport.map("name", "Hacked"),
                headers(TestHttpSupport.uniqueIp(), bobSession.accessToken()));
        assertEquals(403, bobPatchStore.getStatusCode().value());
        assertEquals("FORBIDDEN", bobPatchStore.getBody().path("code").asText());

        PlatformUser admin = insertPlatformAdmin();
        Session adminSession = login(admin.username(), admin.password());
        ResponseEntity<JsonNode> adminCreate = TestHttpSupport.post(restTemplate, url("/api/stores"),
                TestHttpSupport.map("name", "Platform Store"),
                headers(TestHttpSupport.uniqueIp(), adminSession.accessToken()));
        assertEquals(403, adminCreate.getStatusCode().value());
        assertEquals("FORBIDDEN", adminCreate.getBody().path("code").asText());
        ResponseEntity<JsonNode> adminGetStore = TestHttpSupport.get(restTemplate,
                url("/api/stores/" + storeId), headers(TestHttpSupport.uniqueIp(), adminSession.accessToken()));
        assertEquals(403, adminGetStore.getStatusCode().value());
        ResponseEntity<JsonNode> addPlatformAdmin = addMember(aliceSession.accessToken(), storeId,
                admin.id(), "APPROVER");
        assertEquals(403, addPlatformAdmin.getStatusCode().value());
        ResponseEntity<JsonNode> adminMe = TestHttpSupport.get(restTemplate, url("/api/auth/me"),
                headers(TestHttpSupport.uniqueIp(), adminSession.accessToken()));
        assertEquals(0, adminMe.getBody().path("data").path("stores").size());
        assertEquals("PLATFORM_ADMIN", adminMe.getBody().path("data").path("user").path("platform_role").asText());
    }

    @Test
    void memberManagementRulesOwnerProtectionLastAdminAndSoftDisable() {
        RegisteredUser owner = register("owner", PASSWORD);
        Session ownerSession = login(owner.username(), PASSWORD);
        String storeId = createStore(ownerSession.accessToken(), "Rules Store");

        RegisteredUser ops = register("opsuser", PASSWORD);
        Session opsSession = login(ops.username(), PASSWORD);
        ResponseEntity<JsonNode> addOps = addMember(ownerSession.accessToken(), storeId, ops.id(), "OPS");
        assertEquals(201, addOps.getStatusCode().value());
        JsonNode member = addOps.getBody().path("data");
        assertEquals("OPS", member.path("role").asText());
        assertEquals("ACTIVE", member.path("status").asText());
        assertEquals(storeId, member.path("store_id").asText());
        assertEquals(ops.id(), member.path("user_id").asText());
        assertEquals(1, countAudit("STORE_MEMBER_ADDED"));

        ResponseEntity<JsonNode> duplicate = addMember(ownerSession.accessToken(), storeId, ops.id(), "CS");
        assertEquals(409, duplicate.getStatusCode().value());
        assertEquals("STATE_CONFLICT", duplicate.getBody().path("code").asText());
        assertEquals("duplicate_member", duplicate.getBody().path("details").path("reason").asText());

        ResponseEntity<JsonNode> selfAdd = addMember(ownerSession.accessToken(), storeId, owner.id(), "APPROVER");
        assertEquals(403, selfAdd.getStatusCode().value());
        assertEquals("FORBIDDEN", selfAdd.getBody().path("code").asText());

        ResponseEntity<JsonNode> invalidRole = addMember(ownerSession.accessToken(), storeId,
                register("carol1", PASSWORD).id(), "CONSUMER");
        assertEquals(400, invalidRole.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", invalidRole.getBody().path("code").asText());

        ResponseEntity<JsonNode> missingUser = addMember(ownerSession.accessToken(), storeId,
                UUID.randomUUID().toString(), "CS");
        assertEquals(404, missingUser.getStatusCode().value());

        RegisteredUser carol = register("carol", PASSWORD);
        ResponseEntity<JsonNode> addByOps = addMember(opsSession.accessToken(), storeId, carol.id(), "CS");
        assertEquals(403, addByOps.getStatusCode().value());
        assertEquals("FORBIDDEN", addByOps.getBody().path("code").asText());

        ResponseEntity<JsonNode> updateOps = TestHttpSupport.patch(restTemplate,
                url("/api/stores/" + storeId + "/members/" + ops.id()),
                TestHttpSupport.map("role", "CS"),
                headers(TestHttpSupport.uniqueIp(), ownerSession.accessToken()));
        assertEquals(200, updateOps.getStatusCode().value());
        assertEquals("CS", updateOps.getBody().path("data").path("role").asText());
        assertEquals(1, countAudit("STORE_MEMBER_UPDATED"));

        ResponseEntity<JsonNode> badStatus = TestHttpSupport.patch(restTemplate,
                url("/api/stores/" + storeId + "/members/" + ops.id()),
                TestHttpSupport.map("status", "REMOVED"),
                headers(TestHttpSupport.uniqueIp(), ownerSession.accessToken()));
        assertEquals(400, badStatus.getStatusCode().value());

        ResponseEntity<JsonNode> ownerDemote = TestHttpSupport.patch(restTemplate,
                url("/api/stores/" + storeId + "/members/" + owner.id()),
                TestHttpSupport.map("role", "OPS"),
                headers(TestHttpSupport.uniqueIp(), ownerSession.accessToken()));
        assertEquals(409, ownerDemote.getStatusCode().value());
        assertEquals("owner_protected", ownerDemote.getBody().path("details").path("reason").asText());

        ResponseEntity<JsonNode> ownerDisable = TestHttpSupport.patch(restTemplate,
                url("/api/stores/" + storeId + "/members/" + owner.id()),
                TestHttpSupport.map("status", "DISABLED"),
                headers(TestHttpSupport.uniqueIp(), ownerSession.accessToken()));
        assertEquals(409, ownerDisable.getStatusCode().value());

        ResponseEntity<JsonNode> ownerRemove = TestHttpSupport.delete(restTemplate,
                url("/api/stores/" + storeId + "/members/" + owner.id()),
                headers(TestHttpSupport.uniqueIp(), ownerSession.accessToken()));
        assertEquals(409, ownerRemove.getStatusCode().value());
        assertEquals("owner_protected", ownerRemove.getBody().path("details").path("reason").asText());

        // Make a non-owner the only active admin via test fixture, then verify last-admin protection.
        RegisteredUser bob = register("bobadmin", PASSWORD);
        Session bobSession = login(bob.username(), PASSWORD);
        assertEquals(201, addMember(ownerSession.accessToken(), storeId, bob.id(), "STORE_ADMIN")
                .getStatusCode().value());
        jdbcTemplate.update("UPDATE store_members SET status = 'DISABLED' WHERE store_id = ? AND user_id = ?",
                storeId, owner.id());
        ResponseEntity<JsonNode> lastAdminPatch = TestHttpSupport.patch(restTemplate,
                url("/api/stores/" + storeId + "/members/" + bob.id()),
                TestHttpSupport.map("role", "OPS"),
                headers(TestHttpSupport.uniqueIp(), bobSession.accessToken()));
        assertEquals(409, lastAdminPatch.getStatusCode().value());
        assertEquals("last_store_admin", lastAdminPatch.getBody().path("details").path("reason").asText());
        ResponseEntity<JsonNode> lastAdminDelete = TestHttpSupport.delete(restTemplate,
                url("/api/stores/" + storeId + "/members/" + bob.id()),
                headers(TestHttpSupport.uniqueIp(), bobSession.accessToken()));
        assertEquals(409, lastAdminDelete.getStatusCode().value());
        assertEquals("last_store_admin", lastAdminDelete.getBody().path("details").path("reason").asText());

        // Restore owner and exercise soft-disable -> immediate X-Store-Id invalidation -> re-enable.
        jdbcTemplate.update("UPDATE store_members SET status = 'ACTIVE' WHERE store_id = ? AND user_id = ?",
                storeId, owner.id());
        ResponseEntity<JsonNode> probeBefore = TestHttpSupport.get(restTemplate, url("/api/ops/__probe"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), opsSession.accessToken(), null, storeId));
        assertEquals(200, probeBefore.getStatusCode().value(), String.valueOf(probeBefore.getBody()));
        assertEquals("CS", probeBefore.getBody().path("data").path("role").asText());

        ResponseEntity<JsonNode> disabled = TestHttpSupport.patch(restTemplate,
                url("/api/stores/" + storeId + "/members/" + ops.id()),
                TestHttpSupport.map("status", "DISABLED"),
                headers(TestHttpSupport.uniqueIp(), ownerSession.accessToken()));
        assertEquals(200, disabled.getStatusCode().value());
        assertEquals("DISABLED", disabled.getBody().path("data").path("status").asText());
        ResponseEntity<JsonNode> probeAfter = TestHttpSupport.get(restTemplate, url("/api/ops/__probe"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), opsSession.accessToken(), null, storeId));
        assertEquals(403, probeAfter.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", probeAfter.getBody().path("code").asText());
        ResponseEntity<JsonNode> opsMe = TestHttpSupport.get(restTemplate, url("/api/auth/me"),
                headers(TestHttpSupport.uniqueIp(), opsSession.accessToken()));
        assertEquals(0, opsMe.getBody().path("data").path("stores").size());

        ResponseEntity<JsonNode> removed = TestHttpSupport.delete(restTemplate,
                url("/api/stores/" + storeId + "/members/" + ops.id()),
                headers(TestHttpSupport.uniqueIp(), ownerSession.accessToken()));
        assertEquals(200, removed.getStatusCode().value());
        assertEquals("DISABLED", removed.getBody().path("data").path("status").asText());
        assertFalse(removed.getBody().path("data").path("id").asText().isBlank());
        ResponseEntity<JsonNode> removedAgain = TestHttpSupport.delete(restTemplate,
                url("/api/stores/" + storeId + "/members/" + ops.id()),
                headers(TestHttpSupport.uniqueIp(), ownerSession.accessToken()));
        assertEquals(200, removedAgain.getStatusCode().value());
        assertEquals("DISABLED", removedAgain.getBody().path("data").path("status").asText());

        ResponseEntity<JsonNode> reenabled = TestHttpSupport.patch(restTemplate,
                url("/api/stores/" + storeId + "/members/" + ops.id()),
                TestHttpSupport.map("status", "ACTIVE"),
                headers(TestHttpSupport.uniqueIp(), ownerSession.accessToken()));
        assertEquals(200, reenabled.getStatusCode().value());
        ResponseEntity<JsonNode> probeReenabled = TestHttpSupport.get(restTemplate, url("/api/ops/__probe"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), opsSession.accessToken(), null, storeId));
        assertEquals(200, probeReenabled.getStatusCode().value());
    }
}
