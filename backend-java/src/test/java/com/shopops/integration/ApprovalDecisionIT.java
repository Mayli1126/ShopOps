package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.ApprovalTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApprovalDecisionIT extends ApprovalTestBase {

    @Test
    void approveExecutesSynchronouslyWithEventsOutboxAuditAndIdempotency() {
        TestUser admin = newDirectUser("dec_admin", "管理员");
        String store = newStore(admin, "Decision Store");
        TestUser ops = newMember(store, "dec_ops", "OPS", "运营小王");
        TestUser approver = newMember(store, "dec_appr", "APPROVER", "审批人老李");
        String productId = UuidV7.nextString();
        String approvalId = approvalId(publishProposal(store, ops, productId, "dec-key-000001"));
        assertEquals("PENDING_REVIEW", pending(store, productId).get("state"));

        ResponseEntity<JsonNode> approveResponse = approve(store, approver, approvalId,
                "dec-appr-key-1", "同意发布");
        assertEquals(200, approveResponse.getStatusCode().value(), String.valueOf(approveResponse.getBody()));
        JsonNode data = approveResponse.getBody().path("data");
        assertEquals(approvalId, data.path("approval_id").asText());
        assertEquals("EXECUTED", data.path("status").asText());
        assertTrue(data.path("executed").asBoolean());
        assertEquals("ONLINE", data.path("execution_result").path("state").asText());
        assertEquals(1, data.path("execution_result").path("version").asInt());

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT * FROM approval_requests WHERE id = ?", approvalId);
        assertEquals("EXECUTED", row.get("status"));
        assertEquals(approver.id(), row.get("decided_by"));
        assertNotNull(row.get("decided_at"));
        assertEquals("同意发布", row.get("decision_comment"));
        assertNotNull(row.get("executed_at"));
        assertNotNull(row.get("consumed_at"));
        assertEquals(0, ((Number) row.get("execution_attempts")).intValue());
        assertEquals(2L, ((Number) row.get("version")).longValue());
        assertTrue(String.valueOf(row.get("execution_result_json")).contains("ONLINE"));

        assertEquals(3, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ?", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'APPROVED' AND actor_id = ? AND comment = '同意发布'",
                approvalId, approver.id()));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTED' AND actor_id IS NULL", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'approval.decided' AND aggregate_id = ?", store, approvalId));
        Map<String, Object> decidedPayload = jdbcTemplate.queryForMap(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.approval_id')) AS approval_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.approval_mode')) AS approval_mode, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.action_type')) AS action_type, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.status')) AS status "
                        + "FROM outbox_events WHERE store_id = ? AND event_type = 'approval.decided' "
                        + "AND aggregate_id = ?", store, approvalId);
        assertEquals(approvalId, decidedPayload.get("approval_id"));
        assertEquals("APPROVAL", decidedPayload.get("approval_mode"));
        assertEquals("PUBLISH_PRODUCT", decidedPayload.get("action_type"));
        assertEquals("APPROVED", decidedPayload.get("status"));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'approval.executed' AND aggregate_id = ?", store, approvalId));
        Map<String, Object> executedPayload = jdbcTemplate.queryForMap(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.approval_id')) AS approval_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.action_type')) AS action_type, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.biz_type')) AS biz_type, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.biz_id')) AS biz_id "
                        + "FROM outbox_events WHERE store_id = ? AND event_type = 'approval.executed' "
                        + "AND aggregate_id = ?", store, approvalId);
        assertEquals(approvalId, executedPayload.get("approval_id"));
        assertEquals("PUBLISH_PRODUCT", executedPayload.get("action_type"));
        assertEquals("product", executedPayload.get("biz_type"));
        assertEquals(productId, executedPayload.get("biz_id"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE approval_id = ? "
                + "AND action = 'APPROVAL_APPROVED'", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE approval_id = ? "
                + "AND action = 'APPROVAL_EXECUTED'", approvalId));
        assertEquals("ONLINE", pending(store, productId).get("state"));
        assertEquals(1L, ((Number) pending(store, productId).get("version")).longValue());
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                approvalId));

        JsonNode detail = getApproval(store, ops, approvalId).getBody().path("data");
        assertEquals("EXECUTED", detail.path("status").asText());
        assertEquals("审批人老李", detail.path("decided_by_name").asText());
        assertFalse(detail.path("consumed_at").isNull());
        assertEquals("ONLINE", detail.path("execution_result_json").path("state").asText());

        // same idempotency key replays; no duplicate execution/events
        ResponseEntity<JsonNode> replay = approve(store, approver, approvalId, "dec-appr-key-1", "同意发布");
        assertEquals(200, replay.getStatusCode().value());
        assertEquals("EXECUTED", replay.getBody().path("data").path("status").asText());
        assertTrue(replay.getBody().path("data").path("executed").asBoolean());
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTED'", approvalId));

        ResponseEntity<JsonNode> consumed = approve(store, approver, approvalId, "dec-appr-key-2", "再次");
        assertEquals(409, consumed.getStatusCode().value());
        assertEquals("APPROVAL_CONSUMED", consumed.getBody().path("code").asText());
    }

    @Test
    void selfApprovalRoleModeAndTerminalDecisionRules() {
        TestUser admin = newDirectUser("rule_admin", "管理员");
        String store = newStore(admin, "Rules Store");
        TestUser ops = newMember(store, "rule_ops", "OPS", "运营");
        TestUser approver = newMember(store, "rule_appr", "APPROVER", "审批人");
        TestUser cs = newMember(store, "rule_cs", "CS", "客服");
        TestUser outsider = newDirectUser("rule_out", "外部");
        TestUser platformAdmin = newPlatformAdmin();

        String adminProduct = UuidV7.nextString();
        String adminApproval = approvalId(publishProposal(store, admin, adminProduct, "rule-key-000001"));
        ResponseEntity<JsonNode> selfApprove = approve(store, admin, adminApproval, "rule-appr-0001", null);
        assertEquals(200, selfApprove.getStatusCode().value(), String.valueOf(selfApprove.getBody()));
        assertEquals("EXECUTED", selfApprove.getBody().path("data").path("status").asText());
        assertTrue(selfApprove.getBody().path("data").path("executed").asBoolean());
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE approval_id = ? "
                + "AND action = 'APPROVAL_APPROVED' "
                + "AND JSON_EXTRACT(after_json, '$.self_approved') = true", adminApproval));

        // Staff APPROVER still cannot self-approve their own APPROVAL.
        String approverProduct = UuidV7.nextString();
        String approverApproval = approvalId(publishProposal(store, ops, approverProduct, "rule-key-000001b"));
        jdbcTemplate.update("UPDATE approval_requests SET requester_user_id = ? WHERE id = ?",
                approver.id(), approverApproval);
        ResponseEntity<JsonNode> approverSelf = approve(store, approver, approverApproval, "rule-appr-0001b", null);
        assertEquals(403, approverSelf.getStatusCode().value());
        assertEquals("SELF_APPROVAL_FORBIDDEN", approverSelf.getBody().path("code").asText());
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, approverApproval));

        String productId = UuidV7.nextString();
        String approvalId = approvalId(publishProposal(store, ops, productId, "rule-key-000002"));
        ResponseEntity<JsonNode> selfOps = approve(store, ops, approvalId, "rule-appr-0002", null);
        assertEquals(403, selfOps.getStatusCode().value());
        assertEquals("SELF_APPROVAL_FORBIDDEN", selfOps.getBody().path("code").asText());
        ResponseEntity<JsonNode> csApprove = approve(store, cs, approvalId, "rule-appr-0003", null);
        assertEquals(403, csApprove.getStatusCode().value());
        assertEquals("FORBIDDEN", csApprove.getBody().path("code").asText());
        ResponseEntity<JsonNode> outsiderApprove = approve(store, outsider, approvalId, "rule-appr-0004", null);
        assertEquals(403, outsiderApprove.getStatusCode().value());
        ResponseEntity<JsonNode> platformApprove = approve(store, platformAdmin, approvalId, "rule-appr-0005", null);
        assertEquals(403, platformApprove.getStatusCode().value());

        // APPROVE on CONFIRMATION is a mode mismatch
        String order1 = UuidV7.nextString();
        String confirmationId = approvalId(riskProposal(store, ops, order1, "rule-key-000003"));
        ResponseEntity<JsonNode> wrongEndpoint = approve(store, approver, confirmationId, "rule-appr-0006", null);
        assertEquals(409, wrongEndpoint.getStatusCode().value());
        assertEquals("STATE_CONFLICT", wrongEndpoint.getBody().path("code").asText());

        // OPS self-confirmation is allowed and executes synchronously
        ResponseEntity<JsonNode> selfConfirm = confirm(store, ops, confirmationId, "rule-conf-0001", "确认");
        assertEquals(200, selfConfirm.getStatusCode().value(), String.valueOf(selfConfirm.getBody()));
        assertEquals("EXECUTED", selfConfirm.getBody().path("data").path("status").asText());
        assertTrue(selfConfirm.getBody().path("data").path("executed").asBoolean());
        assertEquals("RISK_MARKED", pending(store, order1).get("state"));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'CONFIRMED'", confirmationId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE approval_id = ? "
                + "AND action = 'APPROVAL_CONFIRMED'", confirmationId));

        // approver can reject a separate APPROVAL with mandatory reason
        String rejectProduct = UuidV7.nextString();
        String rejectApproval = approvalId(publishProposal(store, ops, rejectProduct, "rule-key-000004"));
        ResponseEntity<JsonNode> missingReason = reject(store, approver, rejectApproval, "rule-rej-0001", "   ");
        assertEquals(400, missingReason.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", missingReason.getBody().path("code").asText());
        ResponseEntity<JsonNode> tooLongReason = reject(store, approver, rejectApproval, "rule-rej-0002",
                "x".repeat(1025));
        assertEquals(400, tooLongReason.getStatusCode().value());
        ResponseEntity<JsonNode> applicantReject = reject(store, ops, rejectApproval, "rule-rej-0003", "自己拒绝");
        assertEquals(403, applicantReject.getStatusCode().value());
        assertEquals("SELF_APPROVAL_FORBIDDEN", applicantReject.getBody().path("code").asText());
        ResponseEntity<JsonNode> rejected = reject(store, approver, rejectApproval, "rule-rej-0004", "资料不齐");
        assertEquals(200, rejected.getStatusCode().value(), String.valueOf(rejected.getBody()));
        assertEquals("REJECTED", rejected.getBody().path("data").path("status").asText());
        assertFalse(rejected.getBody().path("data").path("executed").asBoolean());
        assertEquals("REJECTED", pending(store, rejectProduct).get("state"));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'REJECTED' AND comment = '资料不齐'", rejectApproval));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.decided' AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.status')) = 'REJECTED'",
                rejectApproval));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE approval_id = ? "
                + "AND action = 'APPROVAL_REJECTED'", rejectApproval));
        assertEquals(409, approve(store, approver, rejectApproval, "rule-appr-0007", null).getStatusCode().value());
        assertEquals(0, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                rejectApproval));

        // request-revision terminates pending approval and resets pending object to DRAFT
        String revisionProduct = UuidV7.nextString();
        String revisionApproval = approvalId(publishProposal(store, ops, revisionProduct, "rule-key-000005"));
        ResponseEntity<JsonNode> revision = requestRevision(store, approver, revisionApproval,
                "rule-rev-0001", "请修改价格");
        assertEquals(200, revision.getStatusCode().value(), String.valueOf(revision.getBody()));
        assertEquals("REVISION_REQUESTED", revision.getBody().path("data").path("status").asText());
        assertEquals("DRAFT", pending(store, revisionProduct).get("state"));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.decided' AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.status')) = 'REVISION_REQUESTED'",
                revisionApproval));
        assertEquals(409, approve(store, approver, revisionApproval, "rule-appr-0008", null).getStatusCode().value());

        // CONFIRMATION reject by applicant is allowed
        String order2 = UuidV7.nextString();
        String confirmation2 = approvalId(riskProposal(store, ops, order2, "rule-key-000006"));
        ResponseEntity<JsonNode> confirmReject = reject(store, ops, confirmation2, "rule-rej-0005", "不需要");
        assertEquals(200, confirmReject.getStatusCode().value(), String.valueOf(confirmReject.getBody()));
        assertEquals("REJECTED", confirmReject.getBody().path("data").path("status").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'CONFIRMED'", confirmation2));
    }

    @Test
    void cancelRulesIdempotencyAndApprovedNotStartedCancellation() {
        TestUser admin = newDirectUser("cancel_admin", "管理员");
        String store = newStore(admin, "Cancel Store");
        TestUser ops = newMember(store, "cancel_ops", "OPS", "运营");
        TestUser approver = newMember(store, "cancel_appr", "APPROVER", "审批人");
        TestUser otherOps = newMember(store, "cancel_ops2", "OPS", "运营二");

        String productId = UuidV7.nextString();
        String approvalId = approvalId(publishProposal(store, ops, productId, "cancel-key-0001"));
        ResponseEntity<JsonNode> forbidden = cancel(store, approver, approvalId, "cancel-req-0001", null);
        assertEquals(403, forbidden.getStatusCode().value());
        assertEquals("FORBIDDEN", forbidden.getBody().path("code").asText());

        ResponseEntity<JsonNode> cancelled = cancel(store, ops, approvalId, "cancel-req-0002", "不发了");
        assertEquals(200, cancelled.getStatusCode().value(), String.valueOf(cancelled.getBody()));
        assertEquals("CANCELLED", cancelled.getBody().path("data").path("status").asText());
        assertFalse(cancelled.getBody().path("data").path("executed").asBoolean());
        assertEquals("DRAFT", pending(store, productId).get("state"));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'CANCELLED'", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.decided' AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.status')) = 'CANCELLED'",
                approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE approval_id = ? "
                + "AND action = 'APPROVAL_CANCELLED'", approvalId));
        // same key replay
        assertEquals(200, cancel(store, ops, approvalId, "cancel-req-0002", "不发了").getStatusCode().value());
        // different key after cancelled -> state conflict; approve after cancel -> conflict
        ResponseEntity<JsonNode> again = cancel(store, ops, approvalId, "cancel-req-0003", null);
        assertEquals(409, again.getStatusCode().value());
        assertEquals("STATE_CONFLICT", again.getBody().path("code").asText());
        assertEquals(409, approve(store, approver, approvalId, "cancel-appr-0001", null).getStatusCode().value());

        // cancel executed approval -> APPROVAL_CONSUMED
        String product2 = UuidV7.nextString();
        String executedId = approvalId(publishProposal(store, ops, product2, "cancel-key-0002"));
        assertEquals(200, approve(store, approver, executedId, "cancel-appr-0002", null).getStatusCode().value());
        ResponseEntity<JsonNode> cancelExecuted = cancel(store, ops, executedId, "cancel-req-0004", null);
        assertEquals(409, cancelExecuted.getStatusCode().value());
        assertEquals("APPROVAL_CONSUMED", cancelExecuted.getBody().path("code").asText());
        assertEquals("EXECUTED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, executedId));

        // APPROVED with retry scheduled (not executing) can still be cancelled by requester
        String product3 = UuidV7.nextString();
        String approvedId = approvalId(publishProposal(store, ops, product3, "cancel-key-0003"));
        setApprovalConfig(store, 24, 3, "[1,2,3]");
        mockControl.failNextRetryable(product3, 1);
        ResponseEntity<JsonNode> approveRetry = approve(store, approver, approvedId, "cancel-appr-0003", null);
        assertEquals(200, approveRetry.getStatusCode().value(), String.valueOf(approveRetry.getBody()));
        assertEquals("APPROVED", approveRetry.getBody().path("data").path("status").asText());
        assertFalse(approveRetry.getBody().path("data").path("executed").asBoolean());
        ResponseEntity<JsonNode> cancelApproved = cancel(store, ops, approvedId, "cancel-req-0005", "撤回");
        assertEquals(200, cancelApproved.getStatusCode().value(), String.valueOf(cancelApproved.getBody()));
        assertEquals("CANCELLED", cancelApproved.getBody().path("data").path("status").asText());
        assertEquals("DRAFT", pending(store, product3).get("state"));
        executionDispatcher.scanDueExecutions(LocalDateTime.now(ZoneOffset.UTC).plusSeconds(60));
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, approvedId));
        assertEquals(0, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                approvedId));
        assertEquals(0, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTED'", approvedId));
    }

    @Test
    void lazyExpiryIsCommittedBeforeApprovalExpiredAndHashVersionChecksApply() {
        TestUser admin = newDirectUser("lazy_admin", "管理员");
        String store = newStore(admin, "Lazy Store");
        TestUser ops = newMember(store, "lazy_ops", "OPS", "运营");
        TestUser approver = newMember(store, "lazy_appr", "APPROVER", "审批人");

        // lazy expiry: transition must commit independently before APPROVAL_EXPIRED is returned
        String expiringProduct = UuidV7.nextString();
        String expiringId = approvalId(publishProposal(store, ops, expiringProduct, "lazy-key-000001"));
        jdbcTemplate.update("UPDATE approval_requests SET expires_at = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1)), expiringId);
        ResponseEntity<JsonNode> expired = approve(store, approver, expiringId, "lazy-appr-0001", null);
        assertEquals(409, expired.getStatusCode().value());
        assertEquals("APPROVAL_EXPIRED", expired.getBody().path("code").asText());
        Map<String, Object> expiringRow = jdbcTemplate.queryForMap(
                "SELECT status, consumed_at, version FROM approval_requests WHERE id = ?", expiringId);
        assertEquals("EXPIRED", expiringRow.get("status"));
        assertNull(expiringRow.get("consumed_at"));
        assertEquals(1L, ((Number) expiringRow.get("version")).longValue());
        assertEquals("DRAFT", pending(store, expiringProduct).get("state"));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXPIRED'", expiringId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.expired'", expiringId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE approval_id = ? "
                + "AND action = 'APPROVAL_EXPIRED'", expiringId));
        assertEquals(0, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                expiringId));
        ResponseEntity<JsonNode> expiredAgain = approve(store, approver, expiringId, "lazy-appr-0002", null);
        assertEquals(409, expiredAgain.getStatusCode().value());
        assertEquals("APPROVAL_EXPIRED", expiredAgain.getBody().path("code").asText());

        // params hash mismatch
        String tamperedProduct = UuidV7.nextString();
        String tamperedId = approvalId(publishProposal(store, ops, tamperedProduct, "lazy-key-000002"));
        jdbcTemplate.update("UPDATE approval_requests SET params_json = "
                + "JSON_SET(params_json, '$.expected_version', 99) WHERE id = ?", tamperedId);
        ResponseEntity<JsonNode> tampered = approve(store, approver, tamperedId, "lazy-appr-0003", null);
        assertEquals(409, tampered.getStatusCode().value());
        assertEquals("APPROVAL_PARAMS_CHANGED", tampered.getBody().path("code").asText());
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, tamperedId));
        assertEquals(0, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                tamperedId));

        // business version changed after proposal
        String staleProduct = UuidV7.nextString();
        String staleId = approvalId(publishProposal(store, ops, staleProduct, "lazy-key-000003"));
        jdbcTemplate.update("UPDATE anomaly_tickets SET version = version + 1 "
                + "WHERE id = ? AND store_id = ? AND anomaly_type = 'T11_MOCK'", staleProduct, store);
        ResponseEntity<JsonNode> stale = approve(store, approver, staleId, "lazy-appr-0004", null);
        assertEquals(409, stale.getStatusCode().value());
        assertEquals("VERSION_CONFLICT", stale.getBody().path("code").asText());
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, staleId));
        assertEquals(0, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                staleId));
    }
}
