package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.authz.Permission;
import com.shopops.authz.StoreAuthzService;
import com.shopops.authz.StorePermissionPolicy;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.support.AuthTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthorizationIntegrationTest extends AuthTestBase {
    private static final String SERVICE_TOKEN = "test-service-token";

    @Autowired
    private StoreAuthzService storeAuthzService;

    @Test
    void d16PermissionMatrixRoleBoundariesAndSelfApproval() {
        RegisteredUser owner = register("authzowner", PASSWORD);
        Session ownerSession = login(owner.username(), PASSWORD);
        String storeId = createStore(ownerSession.accessToken(), "Authz Store");

        RegisteredUser ops = register("authzops", PASSWORD);
        RegisteredUser cs = register("authzcs", PASSWORD);
        RegisteredUser approver = register("authzapprover", PASSWORD);
        assertEquals(201, addMember(ownerSession.accessToken(), storeId, ops.id(), "OPS")
                .getStatusCode().value());
        assertEquals(201, addMember(ownerSession.accessToken(), storeId, cs.id(), "CS")
                .getStatusCode().value());
        assertEquals(201, addMember(ownerSession.accessToken(), storeId, approver.id(), "APPROVER")
                .getStatusCode().value());

        for (Permission permission : Permission.values()) {
            assertTrue(StorePermissionPolicy.allows(com.shopops.authz.StoreRole.STORE_ADMIN, permission),
                    "STORE_ADMIN must have " + permission);
            assertTrue(storeAuthzService.hasPermission(owner.id(), storeId, permission));
        }
        assertTrue(storeAuthzService.hasPermission(ops.id(), storeId, Permission.DRAFT_WRITE));
        assertTrue(storeAuthzService.hasPermission(ops.id(), storeId, Permission.HIGH_RISK_PROPOSE));
        assertFalse(storeAuthzService.hasPermission(ops.id(), storeId, Permission.STORE_MEMBER_MANAGE));
        assertFalse(storeAuthzService.hasPermission(ops.id(), storeId, Permission.STORE_UPDATE));
        assertFalse(storeAuthzService.hasPermission(ops.id(), storeId, Permission.APPROVAL_DECIDE));

        assertTrue(storeAuthzService.hasPermission(cs.id(), storeId, Permission.REFUND_COMPENSATION_PROPOSE));
        assertTrue(storeAuthzService.hasPermission(cs.id(), storeId, Permission.SUPPORT_HANDLE));
        assertFalse(storeAuthzService.hasPermission(cs.id(), storeId, Permission.DRAFT_WRITE));
        assertFalse(storeAuthzService.hasPermission(cs.id(), storeId, Permission.HIGH_RISK_PROPOSE));
        assertFalse(storeAuthzService.hasPermission(cs.id(), storeId, Permission.APPROVAL_DECIDE));
        assertFalse(storeAuthzService.hasPermission(cs.id(), storeId, Permission.STORE_MEMBER_MANAGE));

        assertTrue(storeAuthzService.hasPermission(approver.id(), storeId, Permission.APPROVAL_DECIDE));
        assertFalse(storeAuthzService.hasPermission(approver.id(), storeId, Permission.DRAFT_WRITE));
        assertFalse(storeAuthzService.hasPermission(approver.id(), storeId, Permission.HIGH_RISK_PROPOSE));
        assertFalse(storeAuthzService.hasPermission(approver.id(), storeId, Permission.STORE_MEMBER_MANAGE));

        @SuppressWarnings("unused")
        RegisteredUser requester = register("requester", PASSWORD);
        storeAuthzService.assertCanDecideApproval(storeId, owner.id(), requester.id(), "APPROVAL");
        storeAuthzService.assertCanDecideApproval(storeId, owner.id(), owner.id(), "APPROVAL");
        storeAuthzService.assertCanDecideApproval(storeId, approver.id(), requester.id(), "APPROVAL");
        ApiException self = assertThrows(ApiException.class, () ->
                storeAuthzService.assertCanDecideApproval(storeId, approver.id(), approver.id(), "APPROVAL"));
        assertEquals(ErrorCode.SELF_APPROVAL_FORBIDDEN, self.getErrorCode());
        ApiException opsApprove = assertThrows(ApiException.class, () ->
                storeAuthzService.assertCanDecideApproval(storeId, ops.id(), owner.id(), "APPROVAL"));
        assertEquals(ErrorCode.FORBIDDEN, opsApprove.getErrorCode());
        ApiException csApprove = assertThrows(ApiException.class, () ->
                storeAuthzService.assertCanDecideApproval(storeId, cs.id(), owner.id(), "APPROVAL"));
        assertEquals(ErrorCode.FORBIDDEN, csApprove.getErrorCode());
        storeAuthzService.assertCanConfirm(storeId, owner.id(), owner.id());

        jdbcTemplate.update("UPDATE store_members SET status = 'DISABLED' WHERE store_id = ? AND user_id = ?",
                storeId, ops.id());
        assertTrue(storeAuthzService.findActiveMembership(ops.id(), storeId).isEmpty());
        assertFalse(storeAuthzService.hasPermission(ops.id(), storeId, Permission.OPS_READ));

        PlatformUser platformAdmin = insertPlatformAdmin();
        assertTrue(storeAuthzService.findActiveMembership(platformAdmin.id(), storeId).isEmpty());
        assertFalse(storeAuthzService.hasPermission(platformAdmin.id(), storeId, Permission.OPS_READ));
        ApiException adminApprove = assertThrows(ApiException.class, () ->
                storeAuthzService.assertCanDecideApproval(storeId, platformAdmin.id(), owner.id(), "APPROVAL"));
        assertEquals(ErrorCode.FORBIDDEN, adminApprove.getErrorCode());
    }

    @Test
    void internalAuthzCheckRequiresServiceTokenAndReturnsPermissions() {
        RegisteredUser owner = register("intowner", PASSWORD);
        Session ownerSession = login(owner.username(), PASSWORD);
        String storeId = createStore(ownerSession.accessToken(), "Internal Authz Store");
        RegisteredUser ops = register("intops", PASSWORD);
        assertEquals(201, addMember(ownerSession.accessToken(), storeId, ops.id(), "OPS")
                .getStatusCode().value());

        var body = TestHttpSupport.map("user_id", ops.id(), "store_id", storeId,
                "permission", "STORE_MEMBER_MANAGE");
        ResponseEntity<JsonNode> noToken = TestHttpSupport.post(restTemplate,
                url("/api/internal/authz/check"), body,
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null));
        assertEquals(401, noToken.getStatusCode().value());
        assertEquals("UNAUTHORIZED", noToken.getBody().path("code").asText());

        var wrongHeaders = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null);
        wrongHeaders.set("X-Service-Token", "wrong-token");
        ResponseEntity<JsonNode> wrongToken = TestHttpSupport.post(restTemplate,
                url("/api/internal/authz/check"), body, wrongHeaders);
        assertEquals(401, wrongToken.getStatusCode().value());

        var tokenHeaders = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null);
        tokenHeaders.set("X-Service-Token", SERVICE_TOKEN);
        ResponseEntity<JsonNode> denied = TestHttpSupport.post(restTemplate,
                url("/api/internal/authz/check"), body, tokenHeaders);
        assertEquals(200, denied.getStatusCode().value());
        assertFalse(denied.getBody().path("data").path("allowed").asBoolean());
        assertEquals(List.of("OPS"), toList(denied.getBody().path("data").path("roles")));
        assertEquals(storeId, denied.getBody().path("data").path("store_id").asText());
        assertEquals(ops.id(), denied.getBody().path("data").path("user_id").asText());

        ResponseEntity<JsonNode> allowed = TestHttpSupport.post(restTemplate,
                url("/api/internal/authz/check"),
                TestHttpSupport.map("user_id", ops.id(), "store_id", storeId, "permission", "DRAFT_WRITE"),
                tokenHeaders);
        assertEquals(200, allowed.getStatusCode().value());
        assertTrue(allowed.getBody().path("data").path("allowed").asBoolean());

        ResponseEntity<JsonNode> defaultMember = TestHttpSupport.post(restTemplate,
                url("/api/internal/authz/check"),
                TestHttpSupport.map("user_id", ops.id(), "store_id", storeId),
                tokenHeaders);
        assertTrue(defaultMember.getBody().path("data").path("allowed").asBoolean());

        ResponseEntity<JsonNode> unknownPermission = TestHttpSupport.post(restTemplate,
                url("/api/internal/authz/check"),
                TestHttpSupport.map("user_id", ops.id(), "store_id", storeId, "permission", "NOT_A_PERMISSION"),
                tokenHeaders);
        assertEquals(400, unknownPermission.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", unknownPermission.getBody().path("code").asText());

        String invalidStore = TestHttpSupport.post(restTemplate,
                url("/api/internal/authz/check"),
                TestHttpSupport.map("user_id", ops.id(), "store_id", "bad", "permission", "DRAFT_WRITE"),
                tokenHeaders).getBody().path("code").asText();
        assertEquals("VALIDATION_ERROR", invalidStore);

        PlatformUser platformAdmin = insertPlatformAdmin();
        ResponseEntity<JsonNode> platform = TestHttpSupport.post(restTemplate,
                url("/api/internal/authz/check"),
                TestHttpSupport.map("user_id", platformAdmin.id(), "store_id", storeId, "permission", "OPS_READ"),
                tokenHeaders);
        assertEquals(200, platform.getStatusCode().value());
        assertFalse(platform.getBody().path("data").path("allowed").asBoolean());
        assertEquals(0, platform.getBody().path("data").path("roles").size());
    }

    private static List<String> toList(JsonNode array) {
        java.util.List<String> values = new java.util.ArrayList<>();
        array.forEach(node -> values.add(node.asText()));
        return values;
    }
}
