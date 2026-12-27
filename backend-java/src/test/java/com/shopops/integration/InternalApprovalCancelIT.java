package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.ApprovalTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InternalApprovalCancelIT extends ApprovalTestBase {
    private static final String SERVICE_TOKEN = "test-service-token";

    @Test
    void cancelsOwnPendingApprovalReplaysIdempotentlyAndSupportsEmptyBody() {
        TestUser admin = newDirectUser("ic_admin", "管理员");
        String store = newStore(admin, "Cancel Store");
        TestUser ops = newMember(store, "ic_ops", "OPS", "运营");
        String runId = UuidV7.nextString();
        String productId = UuidV7.nextString();
        ResponseEntity<JsonNode> proposal = propose(store, ops, "ic-propose-key-0001",
                "PUBLISH_PRODUCT", "APPROVAL", Map.of("product_id", productId),
                "取消测试发布", null);
        String approvalId = approvalId(proposal);
        jdbcTemplate.update("UPDATE approval_requests SET agent_run_id = ? WHERE id = ?",
                runId, approvalId);
        String token = jwtService.issueDelegationToken(ops.id(), store, runId, 3600);
        Map<String, Object> body = TestHttpSupport.map("reason", "run cancelled");

        ResponseEntity<JsonNode> cancelled = cancel(approvalId, token, runId,
                "ic-cancel-key-0001", body, SERVICE_TOKEN);
        assertEquals(200, cancelled.getStatusCode().value(), String.valueOf(cancelled.getBody()));
        assertEquals("OK", cancelled.getBody().path("code").asText());
        JsonNode data = cancelled.getBody().path("data");
        assertEquals(approvalId, data.path("approval_id").asText());
        assertEquals("CANCELLED", data.path("status").asText());
        assertFalse(data.path("executed").asBoolean());
        Map<String, Object> row = approvalRow(approvalId);
        assertEquals("CANCELLED", row.get("status"));
        assertEquals(ops.id(), row.get("decided_by"));
        assertEquals("run cancelled", row.get("decision_comment"));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'CANCELLED'", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.decided' "
                + "AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.status')) = 'CANCELLED'", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE approval_id = ? "
                + "AND action = 'APPROVAL_CANCELLED'", approvalId));

        // Replay with the same Idempotency-Key returns the first result without new events.
        ResponseEntity<JsonNode> replay = cancel(approvalId, token, runId,
                "ic-cancel-key-0001", body, SERVICE_TOKEN);
        assertEquals(200, replay.getStatusCode().value(), String.valueOf(replay.getBody()));
        assertEquals(cancelled.getBody().path("data"), replay.getBody().path("data"));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'CANCELLED'", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.decided'", approvalId));

        // Same key with a different reason is an idempotency conflict.
        ResponseEntity<JsonNode> conflict = cancel(approvalId, token, runId,
                "ic-cancel-key-0001", TestHttpSupport.map("reason", "different reason"),
                SERVICE_TOKEN);
        assertEquals(409, conflict.getStatusCode().value(), String.valueOf(conflict.getBody()));
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.getBody().path("code").asText());

        // A new key on an already-cancelled approval is a state conflict.
        ResponseEntity<JsonNode> again = cancel(approvalId, token, runId,
                "ic-cancel-key-0002", Map.of(), SERVICE_TOKEN);
        assertEquals(409, again.getStatusCode().value(), String.valueOf(again.getBody()));
        assertEquals("STATE_CONFLICT", again.getBody().path("code").asText());
        assertEquals("CANCELLED", approvalRow(approvalId).get("status"));

        // Null/empty body is accepted and reason stays null.
        String secondProduct = UuidV7.nextString();
        String secondApproval = approvalId(propose(store, ops, "ic-propose-key-0002",
                "PUBLISH_PRODUCT", "APPROVAL", Map.of("product_id", secondProduct),
                "无原因取消", null));
        ResponseEntity<JsonNode> noBody = cancel(secondApproval, token, runId,
                "ic-cancel-key-0003", null, SERVICE_TOKEN);
        assertEquals(200, noBody.getStatusCode().value(), String.valueOf(noBody.getBody()));
        assertEquals("CANCELLED", noBody.getBody().path("data").path("status").asText());
        assertEquals(null, approvalRow(secondApproval).get("decision_comment"));
    }

    @Test
    void rejectsNonRequesterCrossStoreAndRunMismatchWithoutLeakingDetails() {
        TestUser admin = newDirectUser("icr_admin", "管理员");
        String store = newStore(admin, "Cancel Guard Store");
        TestUser ops = newMember(store, "icr_ops", "OPS", "运营");
        TestUser otherOps = newMember(store, "icr_other", "OPS", "其他运营");
        TestUser otherAdmin = newDirectUser("icr_badmin", "他店管理员");
        String otherStore = newStore(otherAdmin, "Other Store");
        TestUser otherStoreOps = newMember(otherStore, "icr_bops", "OPS", "他店运营");
        String summary = "敏感审批摘要-不应泄露";
        String productId = UuidV7.nextString();
        String approvalId = approvalId(propose(store, ops, "icr-propose-key-0001",
                "PUBLISH_PRODUCT", "APPROVAL", Map.of("product_id", productId),
                summary, null));
        String runId = UuidV7.nextString();

        // Non-requester in same store -> FORBIDDEN, no approval detail leak.
        String otherToken = jwtService.issueDelegationToken(otherOps.id(), store, runId, 3600);
        ResponseEntity<JsonNode> forbidden = cancel(approvalId, otherToken, runId,
                "icr-cancel-key-0001", Map.of(), SERVICE_TOKEN);
        assertEquals(403, forbidden.getStatusCode().value(), String.valueOf(forbidden.getBody()));
        assertEquals("FORBIDDEN", forbidden.getBody().path("code").asText());
        assertNoApprovalDetails(forbidden.getBody(), summary, productId, approvalId);

        // Delegation token for another store -> CROSS_STORE_ACCESS, no detail leak.
        String otherStoreToken = jwtService.issueDelegationToken(otherStoreOps.id(), otherStore,
                runId, 3600);
        ResponseEntity<JsonNode> crossStore = cancel(approvalId, otherStoreToken, runId,
                "icr-cancel-key-0002", Map.of(), SERVICE_TOKEN);
        assertEquals(403, crossStore.getStatusCode().value(), String.valueOf(crossStore.getBody()));
        assertEquals("CROSS_STORE_ACCESS", crossStore.getBody().path("code").asText());
        assertNoApprovalDetails(crossStore.getBody(), summary, productId, approvalId);

        // Approval bound to another agent_run_id cannot be cancelled by this run.
        jdbcTemplate.update("UPDATE approval_requests SET agent_run_id = ? WHERE id = ?",
                UuidV7.nextString(), approvalId);
        String opsToken = jwtService.issueDelegationToken(ops.id(), store, runId, 3600);
        ResponseEntity<JsonNode> runMismatch = cancel(approvalId, opsToken, runId,
                "icr-cancel-key-0003", Map.of(), SERVICE_TOKEN);
        assertEquals(403, runMismatch.getStatusCode().value(),
                String.valueOf(runMismatch.getBody()));
        assertEquals("FORBIDDEN", runMismatch.getBody().path("code").asText());
        assertNoApprovalDetails(runMismatch.getBody(), summary, productId, approvalId);

        assertEquals("PENDING", approvalRow(approvalId).get("status"));
        assertEquals(0, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'CANCELLED'", approvalId));
    }

    @Test
    void enforcesAuthHeadersValidationAndIdempotencyKey() {
        TestUser admin = newDirectUser("ica_admin", "管理员");
        String store = newStore(admin, "Cancel Auth Store");
        TestUser ops = newMember(store, "ica_ops", "OPS", "运营");
        String approvalId = approvalId(propose(store, ops, "ica-propose-key-0001",
                "PUBLISH_PRODUCT", "APPROVAL", Map.of("product_id", UuidV7.nextString()),
                "鉴权校验", null));
        String runId = UuidV7.nextString();
        String token = jwtService.issueDelegationToken(ops.id(), store, runId, 3600);

        ResponseEntity<JsonNode> noService = cancel(approvalId, token, runId,
                "ica-cancel-key-0001", Map.of(), null);
        assertEquals(401, noService.getStatusCode().value(), String.valueOf(noService.getBody()));
        assertEquals("UNAUTHORIZED", noService.getBody().path("code").asText());

        ResponseEntity<JsonNode> wrongService = cancel(approvalId, token, runId,
                "ica-cancel-key-0001", Map.of(), "wrong-service-token");
        assertEquals(401, wrongService.getStatusCode().value(), String.valueOf(wrongService.getBody()));

        HttpHeaders noBearer = TestHttpSupport.jsonHeaders();
        noBearer.set("X-Service-Token", SERVICE_TOKEN);
        noBearer.set("X-Agent-Run-Id", runId);
        noBearer.set("X-Trace-Id", "trace-ica-1");
        noBearer.set("Idempotency-Key", "ica-cancel-key-0001");
        ResponseEntity<JsonNode> noToken = TestHttpSupport.post(restTemplate,
                url("/api/internal/approvals/" + approvalId + "/cancel"), Map.of(), noBearer);
        assertEquals(401, noToken.getStatusCode().value(), String.valueOf(noToken.getBody()));

        String expired = jwtService.issueDelegationToken(ops.id(), store, runId, -60);
        ResponseEntity<JsonNode> expiredResp = cancel(approvalId, expired, runId,
                "ica-cancel-key-0001", Map.of(), SERVICE_TOKEN);
        assertEquals(401, expiredResp.getStatusCode().value(), String.valueOf(expiredResp.getBody()));
        assertEquals("DELEGATION_EXPIRED", expiredResp.getBody().path("code").asText());

        ResponseEntity<JsonNode> runMismatch = cancel(approvalId, token, UuidV7.nextString(),
                "ica-cancel-key-0001", Map.of(), SERVICE_TOKEN);
        assertEquals(403, runMismatch.getStatusCode().value(), String.valueOf(runMismatch.getBody()));
        assertEquals("FORBIDDEN", runMismatch.getBody().path("code").asText());

        ResponseEntity<JsonNode> badApprovalId = cancel("not-a-uuid", token, runId,
                "ica-cancel-key-0001", Map.of(), SERVICE_TOKEN);
        assertEquals(400, badApprovalId.getStatusCode().value(),
                String.valueOf(badApprovalId.getBody()));
        assertEquals("VALIDATION_ERROR", badApprovalId.getBody().path("code").asText());

        ResponseEntity<JsonNode> longReason = cancel(approvalId, token, runId,
                "ica-cancel-key-0001", Map.of("reason", "x".repeat(513)), SERVICE_TOKEN);
        assertEquals(400, longReason.getStatusCode().value(), String.valueOf(longReason.getBody()));
        assertEquals("VALIDATION_ERROR", longReason.getBody().path("code").asText());

        ResponseEntity<JsonNode> extraField = cancel(approvalId, token, runId,
                "ica-cancel-key-0001", TestHttpSupport.map("reason", "ok", "extra", "bad"),
                SERVICE_TOKEN);
        assertEquals(400, extraField.getStatusCode().value(), String.valueOf(extraField.getBody()));
        assertEquals("VALIDATION_ERROR", extraField.getBody().path("code").asText());

        ResponseEntity<JsonNode> nonObjectBody = cancelRaw(approvalId, token, runId,
                "ica-cancel-key-0001", "not-an-object", "trace-ica-2", SERVICE_TOKEN);
        assertEquals(400, nonObjectBody.getStatusCode().value(),
                String.valueOf(nonObjectBody.getBody()));

        ResponseEntity<JsonNode> noIdem = cancel(approvalId, token, runId, null, Map.of(),
                SERVICE_TOKEN);
        assertEquals(400, noIdem.getStatusCode().value(), String.valueOf(noIdem.getBody()));
        assertEquals("VALIDATION_ERROR", noIdem.getBody().path("code").asText());

        ResponseEntity<JsonNode> shortIdem = cancel(approvalId, token, runId, "short",
                Map.of(), SERVICE_TOKEN);
        assertEquals(400, shortIdem.getStatusCode().value(), String.valueOf(shortIdem.getBody()));
        assertEquals("VALIDATION_ERROR", shortIdem.getBody().path("code").asText());

        assertEquals("PENDING", approvalRow(approvalId).get("status"));
    }

    @Test
    void executedOrNonPendingApprovalCannotBeCancelledAndExecutedWorkIsNotRolledBack() {
        TestUser admin = newDirectUser("ice_admin", "管理员");
        String store = newStore(admin, "Cancel Conflict Store");
        TestUser ops = newMember(store, "ice_ops", "OPS", "运营");
        TestUser approver = newMember(store, "ice_appr", "APPROVER", "审批人");
        String runId = UuidV7.nextString();
        String token = jwtService.issueDelegationToken(ops.id(), store, runId, 3600);
        String productId = UuidV7.nextString();
        String approvalId = approvalId(propose(store, ops, "ice-propose-key-0001",
                "PUBLISH_PRODUCT", "APPROVAL", Map.of("product_id", productId),
                "执行后不可取消", null));

        ResponseEntity<JsonNode> approved = approve(store, approver, approvalId,
                "ice-approve-key-0001", null);
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("EXECUTED", approved.getBody().path("data").path("status").asText());
        Map<String, Object> executedRow = approvalRow(approvalId);
        assertEquals("EXECUTED", executedRow.get("status"));
        assertNotNull(executedRow.get("executed_at"));
        String executedAtBefore = String.valueOf(executedRow.get("executed_at"));
        long versionBefore = ((Number) executedRow.get("version")).longValue();
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                approvalId));
        String pendingState = jdbcTemplate.queryForObject(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(evidence_json, '$.state')) "
                        + "FROM anomaly_tickets WHERE id = ? AND store_id = ?", String.class,
                productId, store);
        assertEquals("ONLINE", pendingState);

        ResponseEntity<JsonNode> cancelled = cancel(approvalId, token, runId,
                "ice-cancel-key-0001", TestHttpSupport.map("reason", "try cancel"), SERVICE_TOKEN);
        assertEquals(409, cancelled.getStatusCode().value(), String.valueOf(cancelled.getBody()));
        assertEquals("APPROVAL_CONSUMED", cancelled.getBody().path("code").asText());
        Map<String, Object> after = approvalRow(approvalId);
        assertEquals("EXECUTED", after.get("status"));
        assertEquals(executedAtBefore, String.valueOf(after.get("executed_at")));
        assertEquals(versionBefore, ((Number) after.get("version")).longValue());
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                approvalId));
        assertEquals("ONLINE", jdbcTemplate.queryForObject(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(evidence_json, '$.state')) "
                        + "FROM anomaly_tickets WHERE id = ? AND store_id = ?", String.class,
                productId, store));
        assertEquals(0, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'CANCELLED'", approvalId));

        // Non-pending rejected approval also returns STATE_CONFLICT.
        String secondApproval = approvalId(propose(store, ops, "ice-propose-key-0002",
                "PUBLISH_PRODUCT", "APPROVAL", Map.of("product_id", UuidV7.nextString()),
                "已拒绝不可取消", null));
        ResponseEntity<JsonNode> rejected = reject(store, approver, secondApproval,
                "ice-reject-key-0001", "rejected");
        assertEquals(200, rejected.getStatusCode().value(), String.valueOf(rejected.getBody()));
        assertEquals("REJECTED", rejected.getBody().path("data").path("status").asText());
        ResponseEntity<JsonNode> rejectedCancel = cancel(secondApproval, token, runId,
                "ice-cancel-key-0002", Map.of(), SERVICE_TOKEN);
        assertEquals(409, rejectedCancel.getStatusCode().value(),
                String.valueOf(rejectedCancel.getBody()));
        assertEquals("STATE_CONFLICT", rejectedCancel.getBody().path("code").asText());
        assertEquals("REJECTED", approvalRow(secondApproval).get("status"));
    }

    private void assertNoApprovalDetails(JsonNode body, String summary, String productId,
                                         String approvalId) {
        String text = body.toString();
        assertFalse(text.contains(summary), text);
        assertFalse(text.contains(productId), text);
        assertFalse(text.contains("PUBLISH_PRODUCT"), text);
        assertFalse(text.contains(approvalId), text);
    }

    private Map<String, Object> approvalRow(String approvalId) {
        return jdbcTemplate.queryForMap(
                "SELECT status, decided_by, decision_comment, agent_run_id, executed_at, version "
                        + "FROM approval_requests WHERE id = ?", approvalId);
    }

    private ResponseEntity<JsonNode> cancel(String approvalId, String token, String runId,
                                            String idempotencyKey, Object body, String serviceToken) {
        return cancelRaw(approvalId, token, runId, idempotencyKey, body, "trace-ic-" + UuidV7.nextString(),
                serviceToken);
    }

    private ResponseEntity<JsonNode> cancelRaw(String approvalId, String token, String runId,
                                               String idempotencyKey, Object body, String traceId,
                                               String serviceToken) {
        HttpHeaders headers = TestHttpSupport.jsonHeaders();
        headers.setBearerAuth(token);
        if (serviceToken != null) {
            headers.set("X-Service-Token", serviceToken);
        }
        headers.set("X-Agent-Run-Id", runId);
        headers.set("X-Trace-Id", traceId);
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        return TestHttpSupport.post(restTemplate,
                url("/api/internal/approvals/" + approvalId + "/cancel"), body, headers);
    }
}
