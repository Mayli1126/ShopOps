package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.trace.TraceContextHolder;
import com.shopops.support.ApprovalTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T26 cross-cutting trace coverage: HTTP entry/exit, security/validation error envelopes, internal
 * tool/approval flow, audit/outbox trace ids, background workers and sensitive-data redaction.
 */
class TracePropagationIT extends ApprovalTestBase {
    private static final String SERVICE_TOKEN = "test-service-token";
    private static final Pattern VALID_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    @Test
    void httpEntryExitPropagatesCallerAndGeneratedIdsIncludingErrorEnvelopes() {
        HttpHeaders caller = TestHttpSupport.jsonHeaders();
        caller.set("X-Trace-Id", "trace-t26-http-001");
        caller.set("X-Request-Id", "req-t26-http-001");
        ResponseEntity<JsonNode> ok = TestHttpSupport.get(restTemplate,
                url("/api/ops/health"), caller);
        assertEquals(200, ok.getStatusCode().value(), String.valueOf(ok.getBody()));
        assertEquals("trace-t26-http-001", ok.getBody().path("trace_id").asText());
        assertEquals("req-t26-http-001", ok.getBody().path("request_id").asText());
        assertEquals("trace-t26-http-001", ok.getHeaders().getFirst("X-Trace-Id"));
        assertEquals("req-t26-http-001", ok.getHeaders().getFirst("X-Request-Id"));

        ResponseEntity<JsonNode> generated = TestHttpSupport.get(restTemplate,
                url("/api/ops/health"), TestHttpSupport.jsonHeaders());
        assertEquals(200, generated.getStatusCode().value());
        String generatedTrace = generated.getHeaders().getFirst("X-Trace-Id");
        String generatedRequest = generated.getHeaders().getFirst("X-Request-Id");
        assertValidId(generatedTrace);
        assertValidId(generatedRequest);
        assertEquals(generatedTrace, generated.getBody().path("trace_id").asText());
        assertEquals(generatedRequest, generated.getBody().path("request_id").asText());

        // Security 401 error envelope keeps caller trace and request ids, including headers.
        HttpHeaders unauthorizedHeaders = TestHttpSupport.jsonHeaders();
        unauthorizedHeaders.set("X-Trace-Id", "trace-t26-http-401");
        unauthorizedHeaders.set("X-Request-Id", "req-t26-http-401");
        ResponseEntity<JsonNode> unauthorized = TestHttpSupport.get(restTemplate,
                url("/api/ops/approvals?page=1&page_size=20"), unauthorizedHeaders);
        assertEquals(401, unauthorized.getStatusCode().value(), String.valueOf(unauthorized.getBody()));
        assertEquals("UNAUTHORIZED", unauthorized.getBody().path("code").asText());
        assertEnvelopeTrace(unauthorized, "trace-t26-http-401", "req-t26-http-401");

        // Store interceptor 403 uses the same trace and unified error envelope.
        TestUser admin = newDirectUser("t26e_admin", "管理员");
        newStore(admin, "T26 Error Store");
        HttpHeaders forbiddenHeaders = TestHttpSupport.jsonHeaders();
        forbiddenHeaders.setBearerAuth(admin.token());
        forbiddenHeaders.set("X-Trace-Id", "trace-t26-http-403");
        forbiddenHeaders.set("X-Request-Id", "req-t26-http-403");
        ResponseEntity<JsonNode> forbidden = TestHttpSupport.get(restTemplate,
                url("/api/ops/approvals?page=1&page_size=20"), forbiddenHeaders);
        assertEquals(403, forbidden.getStatusCode().value(), String.valueOf(forbidden.getBody()));
        assertEquals("FORBIDDEN", forbidden.getBody().path("code").asText());
        assertEnvelopeTrace(forbidden, "trace-t26-http-403", "req-t26-http-403");

        // Malformed JSON validation error and unknown route keep caller trace without stack leaks.
        HttpHeaders badJsonHeaders = TestHttpSupport.jsonHeaders();
        badJsonHeaders.set("X-Trace-Id", "trace-t26-http-400");
        badJsonHeaders.set("X-Request-Id", "req-t26-http-400");
        ResponseEntity<JsonNode> malformed = TestHttpSupport.post(restTemplate,
                url("/api/auth/login"), "{not-json".getBytes(StandardCharsets.UTF_8), badJsonHeaders);
        assertEquals(400, malformed.getStatusCode().value(), String.valueOf(malformed.getBody()));
        assertEquals("VALIDATION_ERROR", malformed.getBody().path("code").asText());
        assertEnvelopeTrace(malformed, "trace-t26-http-400", "req-t26-http-400");
        assertFalse(malformed.getBody().toString().contains("not-json"));

        HttpHeaders missingHeaders = TestHttpSupport.jsonHeaders();
        missingHeaders.set("X-Trace-Id", "trace-t26-http-404");
        missingHeaders.set("X-Request-Id", "req-t26-http-404");
        ResponseEntity<JsonNode> notFound = TestHttpSupport.get(restTemplate,
                url("/api/internal/eval/trace-unknown-route"), missingHeaders);
        assertEquals(404, notFound.getStatusCode().value(), String.valueOf(notFound.getBody()));
        assertEquals("NOT_FOUND", notFound.getBody().path("code").asText());
        assertEnvelopeTrace(notFound, "trace-t26-http-404", "req-t26-http-404");
    }

    @Test
    void internalToolApprovalFlowPropagatesTraceToAuditOutboxAndSanitizesSensitiveData() {
        TestUser admin = newDirectUser("t26f_admin", "管理员");
        String store = newStore(admin, "T26 Flow Store");
        TestUser ops = newMember(store, "t26f_ops", "OPS", "运营");
        TestUser approver = newMember(store, "t26f_appr", "APPROVER", "审批人");
        String runId = UuidV7.nextString();
        String delegationTrace = "trace-t26-delegation";
        String delegationRequest = "req-t26-delegation";
        String delegationToken = issueDelegation(ops, store, runId, delegationTrace, delegationRequest);

        String productId = UuidV7.nextString();
        String proposeTrace = "trace-t26-propose";
        String proposeRequest = "req-t26-propose";
        ResponseEntity<JsonNode> proposed = invokeTool(delegationToken, runId,
                "propose_product_publish", Map.of("product_id", productId),
                "t26-propose-key-0001", "call-t26-1", proposeTrace, proposeRequest);
        assertEquals(200, proposed.getStatusCode().value(), String.valueOf(proposed.getBody()));
        assertEquals("OK", proposed.getBody().path("code").asText());
        assertEquals("WAITING_HUMAN", proposed.getBody().path("data").path("status").asText());
        assertEnvelopeTrace(proposed, proposeTrace, proposeRequest);
        String approvalId = proposed.getBody().path("data").path("approval_id").asText();
        assertNotNull(approvalId);
        assertFalse(proposed.getBody().toString().contains(delegationToken));

        Map<String, Object> createdAudit = jdbcTemplate.queryForMap(
                "SELECT run_id, trace_id, after_json FROM audit_logs WHERE approval_id = ? "
                        + "AND action = 'APPROVAL_CREATED'", approvalId);
        assertEquals(runId, createdAudit.get("run_id"));
        assertEquals(proposeTrace, createdAudit.get("trace_id"));
        assertFalse(String.valueOf(createdAudit.get("after_json")).contains(delegationToken));
        Map<String, Object> toolAudit = jdbcTemplate.queryForMap(
                "SELECT run_id, trace_id, after_json FROM audit_logs WHERE action = 'TOOL_INVOKED' "
                        + "AND store_id = ? AND JSON_UNQUOTE(JSON_EXTRACT(after_json, '$.approval_id')) = ?",
                store, approvalId);
        assertEquals(runId, toolAudit.get("run_id"));
        assertEquals(proposeTrace, toolAudit.get("trace_id"));
        assertFalse(String.valueOf(toolAudit.get("after_json")).contains(delegationToken));
        assertFalse(String.valueOf(toolAudit.get("after_json")).contains(SERVICE_TOKEN));

        String approveTrace = "trace-t26-approve";
        String approveRequest = "req-t26-approve";
        ResponseEntity<JsonNode> approved = approveWithTrace(store, approver, approvalId,
                "t26-approve-key-0001", approveTrace, approveRequest,
                "同意 13800138000 password=approveSecret");
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("EXECUTED", approved.getBody().path("data").path("status").asText());
        assertEnvelopeTrace(approved, approveTrace, approveRequest);
        String approveBody = approved.getBody().toString();
        assertFalse(approveBody.contains("13800138000"));
        assertFalse(approveBody.contains("approveSecret"));

        Map<String, Object> decided = jdbcTemplate.queryForMap(
                "SELECT trace_id, payload_json FROM outbox_events WHERE aggregate_id = ? "
                        + "AND event_type = 'approval.decided' ORDER BY created_at DESC LIMIT 1",
                approvalId);
        assertEquals(approveTrace, decided.get("trace_id"));
        assertFalse(String.valueOf(decided.get("payload_json")).contains("13800138000"));
        assertFalse(String.valueOf(decided.get("payload_json")).contains("approveSecret"));
        Map<String, Object> executed = jdbcTemplate.queryForMap(
                "SELECT trace_id, payload_json FROM outbox_events WHERE aggregate_id = ? "
                        + "AND event_type = 'approval.executed'", approvalId);
        assertEquals(approveTrace, executed.get("trace_id"));
        Map<String, Object> approvedAudit = jdbcTemplate.queryForMap(
                "SELECT trace_id, after_json FROM audit_logs WHERE approval_id = ? "
                        + "AND action = 'APPROVAL_APPROVED'", approvalId);
        assertEquals(approveTrace, approvedAudit.get("trace_id"));
        assertFalse(String.valueOf(approvedAudit.get("after_json")).contains("13800138000"));
        assertFalse(String.valueOf(approvedAudit.get("after_json")).contains("approveSecret"));
        Map<String, Object> executedAudit = jdbcTemplate.queryForMap(
                "SELECT trace_id, after_json FROM audit_logs WHERE approval_id = ? "
                        + "AND action = 'APPROVAL_EXECUTED'", approvalId);
        assertEquals(approveTrace, executedAudit.get("trace_id"));

        // Direct ops proposal with PII/secret in summary is masked in response/audit/events.
        String sensitiveProduct = UuidV7.nextString();
        HttpHeaders headers = opsHeaders(ops, store);
        headers.set("Idempotency-Key", "t26-sensitive-propose-0001");
        headers.set("X-Trace-Id", "trace-t26-sensitive");
        headers.set("X-Request-Id", "req-t26-sensitive");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action_type", "PUBLISH_PRODUCT");
        body.put("approval_mode", "APPROVAL");
        body.put("params", Map.of("product_id", sensitiveProduct));
        body.put("summary", "发布 13800138000 password=secret123");
        ResponseEntity<JsonNode> sensitive = TestHttpSupport.post(restTemplate,
                url("/api/ops/actions"), body, headers);
        assertEquals(202, sensitive.getStatusCode().value(), String.valueOf(sensitive.getBody()));
        assertEnvelopeTrace(sensitive, "trace-t26-sensitive", "req-t26-sensitive");
        String sensitiveBody = sensitive.getBody().toString();
        assertFalse(sensitiveBody.contains("13800138000"));
        assertFalse(sensitiveBody.contains("secret123"));
        assertTrue(sensitiveBody.contains("138****8000"));
        assertTrue(sensitiveBody.contains("password=***"));
        String sensitiveApprovalId = sensitive.getBody().path("data").path("approval_id").asText();
        Map<String, Object> sensitiveAudit = jdbcTemplate.queryForMap(
                "SELECT trace_id, after_json FROM audit_logs WHERE approval_id = ? "
                        + "AND action = 'APPROVAL_CREATED'", sensitiveApprovalId);
        assertEquals("trace-t26-sensitive", sensitiveAudit.get("trace_id"));
        assertFalse(String.valueOf(sensitiveAudit.get("after_json")).contains("13800138000"));
        assertFalse(String.valueOf(sensitiveAudit.get("after_json")).contains("secret123"));
        Map<String, Object> sensitiveEvent = jdbcTemplate.queryForMap(
                "SELECT comment FROM approval_events WHERE approval_id = ? "
                        + "AND event_type = 'CREATED'", sensitiveApprovalId);
        assertFalse(String.valueOf(sensitiveEvent.get("comment")).contains("13800138000"));
        assertFalse(String.valueOf(sensitiveEvent.get("comment")).contains("secret123"));
    }

    @Test
    void backgroundApprovalExpiryAndExecutionRetryGenerateAndRecordTraceWithoutHttpContext() {
        TestUser admin = newDirectUser("t26b_admin", "管理员");
        String store = newStore(admin, "T26 Background Store");
        TestUser ops = newMember(store, "t26b_ops", "OPS", "运营");
        TestUser approver = newMember(store, "t26b_appr", "APPROVER", "审批人");
        setApprovalConfig(store, 24, 3, "[0]");

        String expiredProduct = UuidV7.nextString();
        String expiredId = approvalId(publishProposal(store, ops, expiredProduct,
                "t26-bg-exp-key-0001"));
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update("UPDATE approval_requests SET expires_at = ? WHERE id = ?",
                Timestamp.valueOf(now.minusMinutes(1)), expiredId);
        assertNull(MDC.get("trace_id"));
        assertTrue(TraceContextHolder.current().isEmpty());
        assertTrue(expiryService.scanExpiredApprovals(now) >= 1);
        Map<String, Object> expiredOutbox = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM outbox_events WHERE aggregate_id = ? "
                        + "AND event_type = 'approval.expired'", expiredId);
        Map<String, Object> expiredAudit = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM audit_logs WHERE approval_id = ? "
                        + "AND action = 'APPROVAL_EXPIRED'", expiredId);
        String expiryTrace = String.valueOf(expiredOutbox.get("trace_id"));
        assertValidId(expiryTrace);
        assertTrue(expiryTrace.startsWith("sched-approval-expiry-"), expiryTrace);
        assertEquals(expiryTrace, expiredAudit.get("trace_id"));
        assertNull(MDC.get("trace_id"));
        assertNull(MDC.get("request_id"));
        assertTrue(TraceContextHolder.current().isEmpty());

        String retryProduct = UuidV7.nextString();
        String retryId = approvalId(publishProposal(store, ops, retryProduct,
                "t26-bg-retry-key-0001"));
        mockControl.failNextRetryable(retryProduct, 1);
        String approveTrace = "trace-t26-retry-approve";
        ResponseEntity<JsonNode> approved = approveWithTrace(store, approver, retryId,
                "t26-bg-retry-approve-0001", approveTrace, "req-t26-retry-approve", "同意");
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("APPROVED", approved.getBody().path("data").path("status").asText());
        Map<String, Object> retryAudit = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM audit_logs WHERE approval_id = ? "
                        + "AND action = 'APPROVAL_EXECUTION_RETRY_SCHEDULED'", retryId);
        assertEquals(approveTrace, retryAudit.get("trace_id"));

        int dispatched = executionDispatcher.scanDueExecutions(
                LocalDateTime.now(ZoneOffset.UTC).plusSeconds(2));
        assertTrue(dispatched >= 1);
        assertEquals("EXECUTED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, retryId));
        Map<String, Object> retriedOutbox = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM outbox_events WHERE aggregate_id = ? "
                        + "AND event_type = 'approval.executed'", retryId);
        Map<String, Object> retriedAudit = jdbcTemplate.queryForMap(
                "SELECT trace_id FROM audit_logs WHERE approval_id = ? "
                        + "AND action = 'APPROVAL_EXECUTED'", retryId);
        String retryTrace = String.valueOf(retriedOutbox.get("trace_id"));
        assertValidId(retryTrace);
        assertTrue(retryTrace.startsWith("sched-approval-execution-"), retryTrace);
        assertEquals(retryTrace, retriedAudit.get("trace_id"));
        assertNull(MDC.get("trace_id"));
        assertNull(MDC.get("request_id"));
        assertTrue(TraceContextHolder.current().isEmpty());
    }

    @Test
    void failedLoginErrorAndAuditCarryTraceWithoutLeakingSecrets() {
        String username = "trace_secret_user_" + UuidV7.nextString().substring(0, 8);
        String wrongPassword = "WrongPassword!987";
        HttpHeaders headers = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null);
        headers.set("X-Trace-Id", "trace-t26-login-fail");
        headers.set("X-Request-Id", "req-t26-login-fail");
        ResponseEntity<JsonNode> response = TestHttpSupport.post(restTemplate, url("/api/auth/login"),
                TestHttpSupport.map("username", username, "password", wrongPassword), headers);
        assertEquals(401, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertEquals("UNAUTHORIZED", response.getBody().path("code").asText());
        assertEnvelopeTrace(response, "trace-t26-login-fail", "req-t26-login-fail");
        assertFalse(response.getBody().toString().contains(wrongPassword));
        assertFalse(response.getBody().toString().contains(username));

        Map<String, Object> audit = jdbcTemplate.queryForMap(
                "SELECT trace_id, after_json FROM audit_logs WHERE action = 'AUTH_LOGIN_FAILED' "
                        + "ORDER BY created_at DESC LIMIT 1");
        assertEquals("trace-t26-login-fail", audit.get("trace_id"));
        String after = String.valueOf(audit.get("after_json"));
        assertFalse(after.contains(wrongPassword));
        assertFalse(after.contains(username));
    }

    private String issueDelegation(TestUser user, String storeId, String runId,
                                   String traceId, String requestId) {
        HttpHeaders headers = TestHttpSupport.jsonHeaders();
        headers.setBearerAuth(user.token());
        headers.set("X-Service-Token", SERVICE_TOKEN);
        headers.set("X-Trace-Id", traceId);
        headers.set("X-Request-Id", requestId);
        ResponseEntity<JsonNode> response = TestHttpSupport.post(restTemplate,
                url("/api/internal/auth/delegation"),
                TestHttpSupport.map("store_id", storeId, "run_id", runId), headers);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertEnvelopeTrace(response, traceId, requestId);
        return response.getBody().path("data").path("delegation_token").asText();
    }

    private ResponseEntity<JsonNode> invokeTool(String delegationToken, String runId, String tool,
                                                Map<String, Object> args, String idempotencyKey,
                                                String callId, String traceId, String requestId) {
        HttpHeaders headers = TestHttpSupport.jsonHeaders();
        headers.setBearerAuth(delegationToken);
        headers.set("X-Service-Token", SERVICE_TOKEN);
        headers.set("X-Agent-Run-Id", runId);
        headers.set("X-Trace-Id", traceId);
        headers.set("X-Request-Id", requestId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tool_name", tool);
        body.put("args", args);
        body.put("run_id", runId);
        body.put("step_id", "step-t26");
        body.put("call_id", callId);
        body.put("idempotency_key", idempotencyKey);
        return TestHttpSupport.post(restTemplate, url("/api/internal/tools/invoke"), body, headers);
    }

    private ResponseEntity<JsonNode> approveWithTrace(String storeId, TestUser user,
                                                      String approvalId, String idempotencyKey,
                                                      String traceId, String requestId,
                                                      String comment) {
        HttpHeaders headers = opsHeaders(user, storeId);
        headers.set("Idempotency-Key", idempotencyKey);
        headers.set("X-Trace-Id", traceId);
        headers.set("X-Request-Id", requestId);
        return TestHttpSupport.post(restTemplate,
                url("/api/ops/approvals/" + approvalId + "/approve"),
                TestHttpSupport.map("comment", comment), headers);
    }

    private static void assertEnvelopeTrace(ResponseEntity<JsonNode> response, String traceId,
                                            String requestId) {
        assertNotNull(response.getBody());
        assertEquals(traceId, response.getBody().path("trace_id").asText());
        assertEquals(requestId, response.getBody().path("request_id").asText());
        assertEquals(traceId, response.getHeaders().getFirst("X-Trace-Id"));
        assertEquals(requestId, response.getHeaders().getFirst("X-Request-Id"));
    }

    private static void assertValidId(String value) {
        assertNotNull(value);
        assertTrue(VALID_ID.matcher(value).matches(), "invalid trace/request id: " + value);
    }
}
