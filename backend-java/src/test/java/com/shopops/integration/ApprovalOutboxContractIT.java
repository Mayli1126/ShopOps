package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.approval.service.ApprovalExpiryService;
import com.shopops.common.id.UuidV7;
import com.shopops.support.ApprovalTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApprovalOutboxContractIT extends ApprovalTestBase {
    private static final String SERVICE_TOKEN = "test-service-token";

    @Autowired
    private ApprovalExpiryService expiryService;

    @Test
    void approvedExecutionOutboxAndAuditCarryRequiredPayloadTraceAndRunId() {
        TestUser admin = newDirectUser("obc_admin", "管理员");
        String store = newStore(admin, "Outbox Contract Store");
        TestUser ops = newMember(store, "obc_ops", "OPS", "运营");
        TestUser approver = newMember(store, "obc_appr", "APPROVER", "审批人");
        String runId = UuidV7.nextString();
        String token = jwtService.issueDelegationToken(ops.id(), store, runId, 3600);
        String productId = UuidV7.nextString();
        ResponseEntity<JsonNode> proposed = invokeTool(token, runId, "propose_product_publish",
                Map.of("product_id", productId), "obc-propose-key-0001", "trace-ob-propose-001");
        assertEquals(200, proposed.getStatusCode().value(), String.valueOf(proposed.getBody()));
        String approvalId = proposed.getBody().path("data").path("approval_id").asText();

        String approveTrace = "trace-ob-approve-001";
        ResponseEntity<JsonNode> approved = approveWithTrace(store, approver, approvalId,
                "obc-approve-key-0001", approveTrace);
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("EXECUTED", approved.getBody().path("data").path("status").asText());
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT status, agent_run_id, version FROM approval_requests WHERE id = ?",
                approvalId);
        assertEquals("EXECUTED", row.get("status"));
        assertEquals(runId, row.get("agent_run_id"));
        assertEquals(2L, ((Number) row.get("version")).longValue());

        Map<String, Object> decided = jdbcTemplate.queryForMap(
                "SELECT trace_id, aggregate_type, aggregate_id, aggregate_version, payload_json, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.approval_id')) AS p_approval_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.approval_mode')) AS p_mode, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.action_type')) AS p_action, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.status')) AS p_status "
                        + "FROM outbox_events WHERE aggregate_id = ? AND event_type = 'approval.decided' "
                        + "ORDER BY created_at DESC, id DESC LIMIT 1", approvalId);
        assertEquals(approveTrace, decided.get("trace_id"));
        assertEquals("APPROVAL", decided.get("aggregate_type"));
        assertEquals(approvalId, decided.get("aggregate_id"));
        assertEquals(1L, ((Number) decided.get("aggregate_version")).longValue());
        assertEquals(approvalId, decided.get("p_approval_id"));
        assertEquals("APPROVAL", decided.get("p_mode"));
        assertEquals("PUBLISH_PRODUCT", decided.get("p_action"));
        assertEquals("APPROVED", decided.get("p_status"));
        JsonNode decidedPayload = readJson(decided.get("payload_json"));
        assertTrue(decidedPayload.has("approval_id") && decidedPayload.has("approval_mode")
                && decidedPayload.has("action_type") && decidedPayload.has("status"));

        Map<String, Object> executed = jdbcTemplate.queryForMap(
                "SELECT trace_id, aggregate_type, aggregate_id, aggregate_version, payload_json, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.approval_id')) AS p_approval_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.action_type')) AS p_action, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.biz_type')) AS p_biz_type, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.biz_id')) AS p_biz_id "
                        + "FROM outbox_events WHERE aggregate_id = ? AND event_type = 'approval.executed'",
                approvalId);
        assertEquals(approveTrace, executed.get("trace_id"));
        assertEquals("APPROVAL", executed.get("aggregate_type"));
        assertEquals(approvalId, executed.get("aggregate_id"));
        assertEquals(2L, ((Number) executed.get("aggregate_version")).longValue());
        assertEquals(approvalId, executed.get("p_approval_id"));
        assertEquals("PUBLISH_PRODUCT", executed.get("p_action"));
        assertEquals("product", executed.get("p_biz_type"));
        assertEquals(productId, executed.get("p_biz_id"));
        JsonNode executedPayload = readJson(executed.get("payload_json"));
        assertTrue(executedPayload.has("approval_id") && executedPayload.has("action_type")
                && executedPayload.has("biz_type") && executedPayload.has("biz_id"));

        Map<String, Object> approvedAudit = jdbcTemplate.queryForMap(
                "SELECT run_id, trace_id FROM audit_logs WHERE approval_id = ? "
                        + "AND action = 'APPROVAL_APPROVED'", approvalId);
        assertEquals(runId, approvedAudit.get("run_id"));
        assertEquals(approveTrace, approvedAudit.get("trace_id"));
        Map<String, Object> executedAudit = jdbcTemplate.queryForMap(
                "SELECT run_id, trace_id FROM audit_logs WHERE approval_id = ? "
                        + "AND action = 'APPROVAL_EXECUTED'", approvalId);
        assertEquals(runId, executedAudit.get("run_id"));
        assertEquals(approveTrace, executedAudit.get("trace_id"));
    }

    @Test
    void failedAndExpiredOutboxPayloadsMatchEventsContract() {
        TestUser admin = newDirectUser("obf_admin", "管理员");
        String store = newStore(admin, "Outbox Failure Contract Store");
        TestUser ops = newMember(store, "obf_ops", "OPS", "运营");
        TestUser approver = newMember(store, "obf_appr", "APPROVER", "审批人");

        String productId = UuidV7.nextString();
        String failedApproval = approvalId(publishProposal(store, ops, productId, "obf-key-fail-0001"));
        mockControl.failTerminal(productId, "VERSION_CONFLICT");
        String failTrace = "trace-ob-fail-001";
        ResponseEntity<JsonNode> failed = approveWithTrace(store, approver, failedApproval,
                "obf-approve-key-0001", failTrace);
        assertEquals(200, failed.getStatusCode().value(), String.valueOf(failed.getBody()));
        assertEquals("EXECUTION_FAILED", failed.getBody().path("data").path("status").asText());
        Map<String, Object> failureEvent = jdbcTemplate.queryForMap(
                "SELECT trace_id, aggregate_type, aggregate_id, aggregate_version, payload_json, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.approval_id')) AS p_approval_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.action_type')) AS p_action, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.error_type')) AS p_error_type, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.error_message')) AS p_error_message "
                        + "FROM outbox_events WHERE aggregate_id = ? AND event_type = 'approval.execution_failed'",
                failedApproval);
        assertEquals(failTrace, failureEvent.get("trace_id"));
        assertEquals("APPROVAL", failureEvent.get("aggregate_type"));
        assertEquals(failedApproval, failureEvent.get("aggregate_id"));
        assertEquals(2L, ((Number) failureEvent.get("aggregate_version")).longValue());
        assertEquals(failedApproval, failureEvent.get("p_approval_id"));
        assertEquals("PUBLISH_PRODUCT", failureEvent.get("p_action"));
        assertEquals("VERSION_CONFLICT", failureEvent.get("p_error_type"));
        assertNotNull(failureEvent.get("p_error_message"));
        assertTrue(String.valueOf(failureEvent.get("p_error_message")).length() > 0);

        String expiredProduct = UuidV7.nextString();
        String expiredApproval = approvalId(publishProposal(store, ops, expiredProduct,
                "obf-key-exp-0001"));
        LocalDateTime past = LocalDateTime.now(ZoneOffset.UTC).minusMinutes(5);
        jdbcTemplate.update("UPDATE approval_requests SET expires_at = ? WHERE id = ?",
                Timestamp.valueOf(past), expiredApproval);
        assertTrue(expiryService.expireOne(expiredApproval, LocalDateTime.now(ZoneOffset.UTC)));
        Map<String, Object> expiredEvent = jdbcTemplate.queryForMap(
                "SELECT aggregate_type, aggregate_id, aggregate_version, payload_json, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.approval_id')) AS p_approval_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.action_type')) AS p_action, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.expires_at')) AS p_expires_at "
                        + "FROM outbox_events WHERE aggregate_id = ? AND event_type = 'approval.expired'",
                expiredApproval);
        assertEquals("APPROVAL", expiredEvent.get("aggregate_type"));
        assertEquals(expiredApproval, expiredEvent.get("aggregate_id"));
        assertEquals(1L, ((Number) expiredEvent.get("aggregate_version")).longValue());
        assertEquals(expiredApproval, expiredEvent.get("p_approval_id"));
        assertEquals("PUBLISH_PRODUCT", expiredEvent.get("p_action"));
        assertNotNull(expiredEvent.get("p_expires_at"));
        JsonNode expiredPayload = readJson(expiredEvent.get("payload_json"));
        assertTrue(expiredPayload.has("approval_id") && expiredPayload.has("action_type")
                && expiredPayload.has("expires_at"));
    }

    private JsonNode readJson(Object value) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(String.valueOf(value));
        } catch (Exception ex) {
            throw new AssertionError("Invalid JSON: " + value, ex);
        }
    }

    private ResponseEntity<JsonNode> invokeTool(String token, String runId, String tool,
                                                Map<String, Object> args, String idemKey,
                                                String traceId) {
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
        body.put("call_id", "call-ob-1");
        body.put("idempotency_key", idemKey);
        return TestHttpSupport.post(restTemplate, url("/api/internal/tools/invoke"), body, headers);
    }

    private ResponseEntity<JsonNode> approveWithTrace(String storeId, TestUser user,
                                                      String approvalId, String idemKey,
                                                      String traceId) {
        HttpHeaders headers = opsHeaders(user, storeId);
        headers.set("X-Trace-Id", traceId);
        headers.set("Idempotency-Key", idemKey);
        return TestHttpSupport.post(restTemplate,
                url("/api/ops/approvals/" + approvalId + "/approve"),
                TestHttpSupport.map("comment", "同意"), headers);
    }
}
