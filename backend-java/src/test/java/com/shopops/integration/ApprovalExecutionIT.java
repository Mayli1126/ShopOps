package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.ApprovalTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApprovalExecutionIT extends ApprovalTestBase {

    @Test
    void phaseOneFailureRollsBackAndPhaseTwoPersistsTerminalFailureAndOutbox() {
        TestUser admin = newDirectUser("exec_admin", "管理员");
        String store = newStore(admin, "Execution Store");
        TestUser ops = newMember(store, "exec_ops", "OPS", "运营");
        TestUser approver = newMember(store, "exec_appr", "APPROVER", "审批人");
        String productId = UuidV7.nextString();
        String approvalId = approvalId(publishProposal(store, ops, productId, "exec-key-000001"));
        mockControl.failTerminal(productId, "VERSION_CONFLICT");

        ResponseEntity<JsonNode> response = approve(store, approver, approvalId, "exec-appr-0001", null);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode data = response.getBody().path("data");
        assertEquals("EXECUTION_FAILED", data.path("status").asText());
        assertFalse(data.path("executed").asBoolean());

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT * FROM approval_requests WHERE id = ?", approvalId);
        assertEquals("EXECUTION_FAILED", row.get("status"));
        assertEquals(1, ((Number) row.get("execution_attempts")).intValue());
        assertEquals("VERSION_CONFLICT", row.get("execution_error_type"));
        String errorMessage = String.valueOf(row.get("execution_error_message"));
        assertTrue(errorMessage.contains("138****8000"));
        assertFalse(errorMessage.contains("13800138000"));
        assertNull(row.get("executed_at"));
        assertNull(row.get("consumed_at"));
        assertEquals(2L, ((Number) row.get("version")).longValue());
        assertEquals(0, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                approvalId));
        assertEquals("PUBLISH_FAILED", pending(store, productId).get("state"));
        assertEquals(0L, ((Number) pending(store, productId).get("version")).longValue());

        assertEquals(3, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ?", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTION_FAILED'", approvalId));
        assertEquals(0, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTED'", approvalId));
        assertEquals(0, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTION_RETRY_SCHEDULED'", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.execution_failed'", approvalId));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.executed'", approvalId));
        Map<String, Object> failedPayload = jdbcTemplate.queryForMap(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.approval_id')) AS approval_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.action_type')) AS action_type, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.error_type')) AS error_type, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.error_message')) AS error_message "
                        + "FROM outbox_events WHERE aggregate_id = ? AND event_type = 'approval.execution_failed'",
                approvalId);
        assertEquals(approvalId, failedPayload.get("approval_id"));
        assertEquals("PUBLISH_PRODUCT", failedPayload.get("action_type"));
        assertEquals("VERSION_CONFLICT", failedPayload.get("error_type"));
        assertTrue(String.valueOf(failedPayload.get("error_message")).contains("138****8000"));
        assertFalse(String.valueOf(failedPayload.get("error_message")).contains("13800138000"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE approval_id = ? "
                + "AND action = 'APPROVAL_EXECUTION_FAILED'", approvalId));
        String auditText = jdbcTemplate.queryForObject(
                "SELECT after_json FROM audit_logs WHERE approval_id = ? AND action = 'APPROVAL_EXECUTION_FAILED'",
                String.class, approvalId);
        assertFalse(auditText.contains("13800138000"));

        JsonNode detail = getApproval(store, ops, approvalId).getBody().path("data");
        assertEquals("EXECUTION_FAILED", detail.path("status").asText());
        assertEquals("VERSION_CONFLICT", detail.path("execution_error_type").asText());
        assertTrue(detail.path("execution_error_message").asText().contains("138****8000"));
        assertTrue(detail.path("consumed_at").isNull());
    }

    @Test
    void retryableFailureBacksOffThenSucceedsWithoutRetryOutboxEvents() {
        TestUser admin = newDirectUser("retry_admin", "管理员");
        String store = newStore(admin, "Retry Store");
        TestUser ops = newMember(store, "retry_ops", "OPS", "运营");
        TestUser approver = newMember(store, "retry_appr", "APPROVER", "审批人");
        setApprovalConfig(store, 24, 3, "[1,2,3]");
        String productId = UuidV7.nextString();
        String approvalId = approvalId(publishProposal(store, ops, productId, "retry-key-000001"));
        mockControl.failNextRetryable(productId, 2);

        ResponseEntity<JsonNode> approve = approve(store, approver, approvalId, "retry-appr-0001", null);
        assertEquals(200, approve.getStatusCode().value(), String.valueOf(approve.getBody()));
        assertEquals("APPROVED", approve.getBody().path("data").path("status").asText());
        assertFalse(approve.getBody().path("data").path("executed").asBoolean());
        assertEquals(1, ((Number) jdbcTemplate.queryForObject(
                "SELECT execution_attempts FROM approval_requests WHERE id = ?", Long.class, approvalId)).intValue());
        assertEquals("TOOL_TIMEOUT", jdbcTemplate.queryForObject(
                "SELECT execution_error_type FROM approval_requests WHERE id = ?", String.class, approvalId));
        assertEquals("APPROVED", pending(store, productId).get("state"));
        assertEquals(0, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTION_RETRY_SCHEDULED'", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.decided'", approvalId));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type IN ('approval.executed','approval.execution_failed')", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE approval_id = ? "
                + "AND action = 'APPROVAL_EXECUTION_RETRY_SCHEDULED'", approvalId));

        LocalDateTime firstRetryAt = latestRetryEventAt(approvalId);
        assertEquals(0, executionDispatcher.scanDueExecutions(firstRetryAt.plusNanos(200_000_000)));
        assertEquals(1, ((Number) jdbcTemplate.queryForObject(
                "SELECT execution_attempts FROM approval_requests WHERE id = ?", Long.class, approvalId)).intValue());

        executionDispatcher.scanDueExecutions(firstRetryAt.plusSeconds(2));
        assertEquals(2, ((Number) jdbcTemplate.queryForObject(
                "SELECT execution_attempts FROM approval_requests WHERE id = ?", Long.class, approvalId)).intValue());
        assertEquals("APPROVED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, approvalId));
        assertEquals(2, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTION_RETRY_SCHEDULED'", approvalId));
        assertEquals(0, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                approvalId));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type IN ('approval.executed','approval.execution_failed')", approvalId));
        assertEquals("APPROVED", pending(store, productId).get("state"));

        LocalDateTime secondRetryAt = latestRetryEventAt(approvalId);
        executionDispatcher.scanDueExecutions(secondRetryAt.plusSeconds(4));
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT * FROM approval_requests WHERE id = ?", approvalId);
        assertEquals("EXECUTED", row.get("status"));
        assertEquals(2, ((Number) row.get("execution_attempts")).intValue());
        assertNotNull(row.get("executed_at"));
        assertNotNull(row.get("consumed_at"));
        assertTrue(String.valueOf(row.get("execution_result_json")).contains("ONLINE"));
        assertEquals(null, row.get("execution_error_type"));
        assertEquals(null, row.get("execution_error_message"));
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTED'", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.executed'", approvalId));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.execution_failed'", approvalId));
        assertEquals("ONLINE", pending(store, productId).get("state"));
        assertEquals(1L, ((Number) pending(store, productId).get("version")).longValue());
    }

    @Test
    void retryExhaustionMarksTerminalFailureAndWritesBackPendingObject() {
        TestUser admin = newDirectUser("exhaust_admin", "管理员");
        String store = newStore(admin, "Exhaust Store");
        TestUser ops = newMember(store, "exhaust_ops", "OPS", "运营");
        TestUser approver = newMember(store, "exhaust_appr", "APPROVER", "审批人");
        setApprovalConfig(store, 24, 2, "[1,1]");
        String productId = UuidV7.nextString();
        String approvalId = approvalId(publishProposal(store, ops, productId, "exhaust-key-0001"));
        mockControl.failNextRetryable(productId, 10);

        ResponseEntity<JsonNode> approve = approve(store, approver, approvalId, "exhaust-appr-0001", null);
        assertEquals(200, approve.getStatusCode().value(), String.valueOf(approve.getBody()));
        assertEquals("APPROVED", approve.getBody().path("data").path("status").asText());

        executionDispatcher.scanDueExecutions(latestRetryEventAt(approvalId).plusSeconds(2));
        assertEquals(2, ((Number) jdbcTemplate.queryForObject(
                "SELECT execution_attempts FROM approval_requests WHERE id = ?", Long.class, approvalId)).intValue());
        assertEquals("APPROVED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, approvalId));
        assertEquals(2, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTION_RETRY_SCHEDULED'", approvalId));

        executionDispatcher.scanDueExecutions(latestRetryEventAt(approvalId).plusSeconds(2));
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT * FROM approval_requests WHERE id = ?", approvalId);
        assertEquals("EXECUTION_FAILED", row.get("status"));
        assertEquals(3, ((Number) row.get("execution_attempts")).intValue());
        assertEquals("TOOL_TIMEOUT", row.get("execution_error_type"));
        assertNull(row.get("consumed_at"));
        assertEquals("PUBLISH_FAILED", pending(store, productId).get("state"));
        assertEquals(0, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                approvalId));
        assertEquals(2, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTION_RETRY_SCHEDULED'", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTION_FAILED'", approvalId));
        assertEquals(0, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTED'", approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.execution_failed'", approvalId));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.executed'", approvalId));
    }

    @Test
    void expiryScannerAndApprovedExpiryPriorityOverExecution() {
        TestUser admin = newDirectUser("exp_admin", "管理员");
        String store = newStore(admin, "Expiry Store");
        TestUser ops = newMember(store, "exp_ops", "OPS", "运营");
        TestUser approver = newMember(store, "exp_appr", "APPROVER", "审批人");

        String productA = UuidV7.nextString();
        String pendingId = approvalId(publishProposal(store, ops, productA, "exp-key-000001"));
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update("UPDATE approval_requests SET expires_at = ? WHERE id = ?",
                Timestamp.valueOf(now.minusMinutes(1)), pendingId);
        assertTrue(expiryService.scanExpiredApprovals(now) >= 1);
        Map<String, Object> expiredRow = jdbcTemplate.queryForMap(
                "SELECT status, consumed_at FROM approval_requests WHERE id = ?", pendingId);
        assertEquals("EXPIRED", expiredRow.get("status"));
        assertNull(expiredRow.get("consumed_at"));
        assertEquals("DRAFT", pending(store, productA).get("state"));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXPIRED'", pendingId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.expired'", pendingId));
        Map<String, Object> expiredPayload = jdbcTemplate.queryForMap(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.approval_id')) AS approval_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.action_type')) AS action_type, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.expires_at')) AS expires_at "
                        + "FROM outbox_events WHERE aggregate_id = ? AND event_type = 'approval.expired'",
                pendingId);
        assertEquals(pendingId, expiredPayload.get("approval_id"));
        assertEquals("PUBLISH_PRODUCT", expiredPayload.get("action_type"));
        assertNotNull(expiredPayload.get("expires_at"));
        assertEquals(0, expiryService.scanExpiredApprovals(now));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE approval_id = ? "
                + "AND action = 'APPROVAL_EXPIRED'", pendingId));

        // APPROVED approval that expires before retry is transitioned to EXPIRED, not executed/failed
        String productB = UuidV7.nextString();
        String approvedId = approvalId(publishProposal(store, ops, productB, "exp-key-000002"));
        mockControl.failNextRetryable(productB, 1);
        ResponseEntity<JsonNode> approved = approve(store, approver, approvedId, "exp-appr-0001", null);
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("APPROVED", approved.getBody().path("data").path("status").asText());
        jdbcTemplate.update("UPDATE approval_requests SET expires_at = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1)), approvedId);
        executionDispatcher.dispatch(approvedId, LocalDateTime.now(ZoneOffset.UTC));
        Map<String, Object> priorityRow = jdbcTemplate.queryForMap(
                "SELECT status, execution_attempts, consumed_at FROM approval_requests WHERE id = ?",
                approvedId);
        assertEquals("EXPIRED", priorityRow.get("status"));
        assertEquals(1, ((Number) priorityRow.get("execution_attempts")).intValue());
        assertNull(priorityRow.get("consumed_at"));
        assertEquals("DRAFT", pending(store, productB).get("state"));
        assertEquals(0, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                approvedId));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXPIRED'", approvedId));
        assertEquals(0, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTED'", approvedId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'approval.expired'", approvedId));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type IN ('approval.executed','approval.execution_failed')", approvedId));
    }

    @Test
    void processedDecisionEventConsumerIsIdempotent() {
        TestUser admin = newDirectUser("event_admin", "管理员");
        String store = newStore(admin, "Event Store");
        TestUser ops = newMember(store, "event_ops", "OPS", "运营");
        TestUser approver = newMember(store, "event_appr", "APPROVER", "审批人");
        String productId = UuidV7.nextString();
        String approvalId = approvalId(publishProposal(store, ops, productId, "event-key-000001"));
        assertEquals(200, approve(store, approver, approvalId, "event-appr-0001", null).getStatusCode().value());
        String eventId = jdbcTemplate.queryForObject(
                "SELECT event_id FROM outbox_events WHERE aggregate_id = ? AND event_type = 'approval.decided'",
                String.class, approvalId);

        var first = executionDispatcher.handleDecisionEvent(eventId, approvalId,
                LocalDateTime.now(ZoneOffset.UTC));
        assertTrue(first.firstDelivery());
        var second = executionDispatcher.handleDecisionEvent(eventId, approvalId,
                LocalDateTime.now(ZoneOffset.UTC));
        assertFalse(second.firstDelivery());
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ? "
                + "AND consumer_name = 'approval-executor'", eventId));
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                approvalId));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'EXECUTED'", approvalId));
        assertEquals("EXECUTED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, approvalId));
    }

    @Test
    void concurrentDecisionsAndCancelRaceProduceExactlyOneOutcome() throws Exception {
        TestUser admin = newDirectUser("race_admin", "管理员");
        String store = newStore(admin, "Race Store");
        TestUser ops = newMember(store, "race_ops", "OPS", "运营");
        TestUser approver = newMember(store, "race_appr", "APPROVER", "审批人");

        String product1 = UuidV7.nextString();
        String approval1 = approvalId(publishProposal(store, ops, product1, "race-key-000001"));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            futures.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return approve(store, approver, approval1, "race-appr-0001", null);
            }));
            futures.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return reject(store, approver, approval1, "race-rej-0001", "并发拒绝");
            }));
            start.countDown();
            int ok = 0;
            int conflict = 0;
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                ResponseEntity<JsonNode> response = future.get(30, TimeUnit.SECONDS);
                if (response.getStatusCode().value() == 200) {
                    ok++;
                } else if (response.getStatusCode().value() == 409) {
                    conflict++;
                    assertTrue(List.of("STATE_CONFLICT", "APPROVAL_CONSUMED")
                            .contains(response.getBody().path("code").asText()));
                } else {
                    throw new AssertionError("Unexpected concurrent decision: "
                            + response.getStatusCode() + " " + response.getBody());
                }
            }
            assertEquals(1, ok);
            assertEquals(1, conflict);
            String finalStatus = jdbcTemplate.queryForObject(
                    "SELECT status FROM approval_requests WHERE id = ?", String.class, approval1);
            assertTrue(List.of("EXECUTED", "REJECTED").contains(finalStatus));
            assertEquals("EXECUTED".equals(finalStatus) ? 1 : 0,
                    count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?", approval1));
            assertEquals("EXECUTED".equals(finalStatus) ? 1 : 0,
                    count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                            + "AND event_type = 'EXECUTED'", approval1));
        } finally {
            pool.shutdownNow();
        }

        // approve vs cancel race: exactly one wins, no executed side effect when cancelled
        String product2 = UuidV7.nextString();
        String approval2 = approvalId(publishProposal(store, ops, product2, "race-key-000002"));
        ExecutorService pool2 = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<ResponseEntity<JsonNode>> approveFuture = pool2.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return approve(store, approver, approval2, "race-appr-0002", null);
            });
            Future<ResponseEntity<JsonNode>> cancelFuture = pool2.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return cancel(store, ops, approval2, "race-cancel-0002", "并发取消");
            });
            start.countDown();
            ResponseEntity<JsonNode> approveResponse = approveFuture.get(30, TimeUnit.SECONDS);
            ResponseEntity<JsonNode> cancelResponse = cancelFuture.get(30, TimeUnit.SECONDS);
            int ok = 0;
            int conflict = 0;
            for (ResponseEntity<JsonNode> response : List.of(approveResponse, cancelResponse)) {
                if (response.getStatusCode().value() == 200) {
                    ok++;
                } else if (response.getStatusCode().value() == 409) {
                    conflict++;
                    assertTrue(List.of("STATE_CONFLICT", "APPROVAL_CONSUMED")
                            .contains(response.getBody().path("code").asText()));
                } else {
                    throw new AssertionError("Unexpected race response: " + response.getStatusCode()
                            + " " + response.getBody());
                }
            }
            Map<String, Object> row = jdbcTemplate.queryForMap(
                    "SELECT status, consumed_at FROM approval_requests WHERE id = ?", approval2);
            String status = String.valueOf(row.get("status"));
            assertTrue(List.of("EXECUTED", "CANCELLED").contains(status));
            if ("EXECUTED".equals(status)) {
                assertEquals(1, ok);
                assertEquals(1, conflict);
                assertNotNull(row.get("consumed_at"));
                assertEquals("ONLINE", pending(store, product2).get("state"));
                assertEquals(1, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                        approval2));
            } else {
                // Either cancel won the lock (approve 409) or approve committed APPROVED first and
                // cancel won before phase 1 started (both 200, final state CANCELLED).
                assertTrue(ok == 2 || (ok == 1 && conflict == 1));
                assertNull(row.get("consumed_at"));
                assertEquals("DRAFT", pending(store, product2).get("state"));
                assertEquals(0, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                        approval2));
            }
        } finally {
            pool2.shutdownNow();
        }

        // same idempotency key concurrent approve executes at most once
        String product3 = UuidV7.nextString();
        String approval3 = approvalId(publishProposal(store, ops, product3, "race-key-000003"));
        String sameKey = "race-appr-same-key";
        ExecutorService pool3 = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool3.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return approve(store, approver, approval3, sameKey, null);
                }));
            }
            start.countDown();
            int ok = 0;
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                ResponseEntity<JsonNode> response = future.get(30, TimeUnit.SECONDS);
                if (response.getStatusCode().value() == 200) {
                    ok++;
                } else if (response.getStatusCode().value() == 409) {
                    assertEquals("REQUEST_IN_PROGRESS", response.getBody().path("code").asText());
                } else {
                    throw new AssertionError("Unexpected same-key response: "
                            + response.getStatusCode() + " " + response.getBody());
                }
            }
            assertTrue(ok >= 1);
            assertEquals(1, count("SELECT COUNT(*) FROM anomaly_actions WHERE approval_id = ?",
                    approval3));
            assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                    + "AND event_type = 'EXECUTED'", approval3));
            assertEquals("EXECUTED", jdbcTemplate.queryForObject(
                    "SELECT status FROM approval_requests WHERE id = ?", String.class, approval3));
        } finally {
            pool3.shutdownNow();
        }
    }

    private LocalDateTime latestRetryEventAt(String approvalId) {
        Timestamp timestamp = jdbcTemplate.queryForObject(
                "SELECT created_at FROM approval_events WHERE approval_id = ? "
                        + "AND event_type = 'EXECUTION_RETRY_SCHEDULED' ORDER BY created_at DESC, id DESC LIMIT 1",
                Timestamp.class, approvalId);
        assertNotNull(timestamp);
        return timestamp.toLocalDateTime();
    }
}
