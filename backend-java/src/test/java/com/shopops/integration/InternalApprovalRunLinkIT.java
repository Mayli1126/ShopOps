package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.ApprovalTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InternalApprovalRunLinkIT extends ApprovalTestBase {
    private static final String SERVICE_TOKEN = "test-service-token";

    @Test
    void toolProposalLinksAgentRunReplaysAndKeepsD29RunScopedCancel() {
        TestUser admin = newDirectUser("rl_admin", "管理员");
        String store = newStore(admin, "Run Link Store");
        TestUser ops = newMember(store, "rl_ops", "OPS", "运营");
        String runId = UuidV7.nextString();
        String token = jwtService.issueDelegationToken(ops.id(), store, runId, 3600);
        String productId = UuidV7.nextString();
        String idemKey = "rl-propose-key-0001";
        String proposeTrace = "trace-rl-propose-001";

        ResponseEntity<JsonNode> first = invokeTool(token, runId, "propose_product_publish",
                Map.of("product_id", productId), idemKey, proposeTrace, "call-rl-1");
        assertEquals(200, first.getStatusCode().value(), String.valueOf(first.getBody()));
        assertEquals("WAITING_HUMAN", first.getBody().path("data").path("status").asText());
        String approvalId = first.getBody().path("data").path("approval_id").asText();
        assertTrue(OpsSupportUuid.isUuid(approvalId));

        Map<String, Object> approval = jdbcTemplate.queryForMap(
                "SELECT agent_run_id, requester_user_id, action_type, approval_mode, status "
                        + "FROM approval_requests WHERE id = ?", approvalId);
        assertEquals(runId, approval.get("agent_run_id"));
        assertEquals(ops.id(), approval.get("requester_user_id"));
        assertEquals("PUBLISH_PRODUCT", approval.get("action_type"));
        assertEquals("APPROVAL", approval.get("approval_mode"));
        assertEquals("PENDING", approval.get("status"));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'CREATED'", approvalId));

        Map<String, Object> createdAudit = jdbcTemplate.queryForMap(
                "SELECT run_id, trace_id, after_json FROM audit_logs WHERE approval_id = ? "
                        + "AND action = 'APPROVAL_CREATED'", approvalId);
        assertEquals(runId, createdAudit.get("run_id"));
        assertEquals(proposeTrace, createdAudit.get("trace_id"));
        assertTrue(String.valueOf(createdAudit.get("after_json")).contains(runId));
        Map<String, Object> toolAudit = jdbcTemplate.queryForMap(
                "SELECT run_id, trace_id, after_json FROM audit_logs WHERE action = 'TOOL_INVOKED' "
                        + "AND store_id = ? AND JSON_UNQUOTE(JSON_EXTRACT(after_json, '$.approval_id')) = ?",
                store, approvalId);
        assertEquals(runId, toolAudit.get("run_id"));
        assertEquals(proposeTrace, toolAudit.get("trace_id"));
        assertFalse(String.valueOf(toolAudit.get("after_json")).contains(token));

        // Same run + same request/idempotency key replays the same approval.
        ResponseEntity<JsonNode> replay = invokeTool(token, runId, "propose_product_publish",
                Map.of("product_id", productId), idemKey, "trace-rl-propose-002", "call-rl-1");
        assertEquals(200, replay.getStatusCode().value(), String.valueOf(replay.getBody()));
        assertEquals("WAITING_HUMAN", replay.getBody().path("data").path("status").asText());
        assertEquals(approvalId, replay.getBody().path("data").path("approval_id").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM approval_requests WHERE store_id = ? "
                + "AND action_type = 'PUBLISH_PRODUCT'", store));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'CREATED'", approvalId));

        // Same idempotency key from a different run is rejected.
        String otherRun = UuidV7.nextString();
        String otherToken = jwtService.issueDelegationToken(ops.id(), store, otherRun, 3600);
        ResponseEntity<JsonNode> crossRun = invokeTool(otherToken, otherRun,
                "propose_product_publish", Map.of("product_id", productId), idemKey,
                "trace-rl-propose-003", "call-rl-2");
        assertEquals(200, crossRun.getStatusCode().value(), String.valueOf(crossRun.getBody()));
        assertEquals("FAILED", crossRun.getBody().path("data").path("status").asText());
        assertEquals("IDEMPOTENCY_CONFLICT",
                crossRun.getBody().path("data").path("error_code").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM approval_requests WHERE store_id = ? "
                + "AND action_type = 'PUBLISH_PRODUCT'", store));

        // D29 cancel from another run is rejected; the approval keeps its agent_run_id.
        ResponseEntity<JsonNode> wrongRunCancel = cancelApproval(approvalId, otherToken, otherRun,
                "rl-cancel-key-other", "trace-rl-cancel-other");
        assertEquals(403, wrongRunCancel.getStatusCode().value(),
                String.valueOf(wrongRunCancel.getBody()));
        assertEquals("FORBIDDEN", wrongRunCancel.getBody().path("code").asText());
        assertFalse(wrongRunCancel.getBody().toString().contains(productId));
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, approvalId));

        // Same run can cancel through the D29 endpoint; audit/outbox carry run_id and trace.
        String cancelTrace = "trace-rl-cancel-same";
        ResponseEntity<JsonNode> sameRunCancel = cancelApproval(approvalId, token, runId,
                "rl-cancel-key-same", cancelTrace);
        assertEquals(200, sameRunCancel.getStatusCode().value(),
                String.valueOf(sameRunCancel.getBody()));
        assertEquals("CANCELLED", sameRunCancel.getBody().path("data").path("status").asText());
        Map<String, Object> cancelAudit = jdbcTemplate.queryForMap(
                "SELECT run_id, trace_id FROM audit_logs WHERE approval_id = ? "
                        + "AND action = 'APPROVAL_CANCELLED'", approvalId);
        assertEquals(runId, cancelAudit.get("run_id"));
        assertEquals(cancelTrace, cancelAudit.get("trace_id"));
        Map<String, Object> decidedEvent = jdbcTemplate.queryForMap(
                "SELECT trace_id, aggregate_type, aggregate_id, aggregate_version, payload_json "
                        + "FROM outbox_events WHERE aggregate_id = ? AND event_type = 'approval.decided' "
                        + "ORDER BY created_at DESC, id DESC LIMIT 1", approvalId);
        assertEquals(cancelTrace, decidedEvent.get("trace_id"));
        assertEquals("APPROVAL", decidedEvent.get("aggregate_type"));
        assertEquals(approvalId, decidedEvent.get("aggregate_id"));
        assertEquals(1L, ((Number) decidedEvent.get("aggregate_version")).longValue());
        assertNotNull(decidedEvent.get("payload_json"));
        assertTrue(String.valueOf(decidedEvent.get("payload_json")).contains("\"status\": \"CANCELLED\""));
    }

    private ResponseEntity<JsonNode> invokeTool(String token, String runId, String tool,
                                                Map<String, Object> args, String idemKey,
                                                String traceId, String callId) {
        HttpHeaders headers = TestHttpSupport.jsonHeaders();
        headers.setBearerAuth(token);
        headers.set("X-Service-Token", SERVICE_TOKEN);
        headers.set("X-Agent-Run-Id", runId);
        headers.set("X-Trace-Id", traceId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tool_name", tool);
        body.put("args", args);
        body.put("run_id", runId);
        body.put("step_id", "step-1");
        body.put("call_id", callId);
        body.put("idempotency_key", idemKey);
        return TestHttpSupport.post(restTemplate, url("/api/internal/tools/invoke"), body, headers);
    }

    private ResponseEntity<JsonNode> cancelApproval(String approvalId, String token, String runId,
                                                    String idemKey, String traceId) {
        HttpHeaders headers = TestHttpSupport.jsonHeaders();
        headers.setBearerAuth(token);
        headers.set("X-Service-Token", SERVICE_TOKEN);
        headers.set("X-Agent-Run-Id", runId);
        headers.set("X-Trace-Id", traceId);
        headers.set("Idempotency-Key", idemKey);
        return TestHttpSupport.post(restTemplate,
                url("/api/internal/approvals/" + approvalId + "/cancel"),
                Map.of("reason", "run cancelled"), headers);
    }

    private static final class OpsSupportUuid {
        static boolean isUuid(String value) {
            try {
                java.util.UUID.fromString(value);
                return true;
            } catch (Exception ex) {
                return false;
            }
        }
    }
}
