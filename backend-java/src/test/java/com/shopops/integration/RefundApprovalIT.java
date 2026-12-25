package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.approval.service.ApprovalExecutionDispatcher;
import com.shopops.approval.service.ApprovalExpiryService;
import com.shopops.common.id.UuidV7;
import com.shopops.support.RefundTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RefundApprovalIT extends RefundTestBase {
    @Autowired
    private ApprovalExpiryService approvalExpiryService;

    @Autowired
    private ApprovalExecutionDispatcher executionDispatcher;

    @Test
    void createRefundActionHandlersLifecycleAndCatalog() {
        TestUser user = newUser("t12_appr");
        PaidSetup paid = createPaidOrder(user, "T12 Approval", 2500, 1, 10);
        String store = paid.store();
        String orderId = paid.order().orderId();
        String itemId = firstOrderItemId(orderId);
        TestUser cs = newOpsUser(store, "CS", "t12_appr_cs");
        TestUser approver = newOpsUser(store, "APPROVER", "t12_appr_approver");
        TestUser ops = newOpsUser(store, "OPS", "t12_appr_ops");

        ResponseEntity<JsonNode> catalog = opsGet(cs, store, "/api/ops/actions/catalog");
        assertEquals(200, catalog.getStatusCode().value(), String.valueOf(catalog.getBody()));
        assertTrue(executorAvailable(catalog.getBody().path("data").path("actions"), "CREATE_REFUND"));
        assertTrue(executorAvailable(catalog.getBody().path("data").path("actions"), "CREATE_COMPENSATION"));
        assertFalse(executorAvailable(catalog.getBody().path("data").path("actions"), "ADJUST_INVENTORY"));

        // CREATE_REFUND from ops actions, version conflict at approval decision.
        ResponseEntity<JsonNode> proposed = proposeRefund(cs, store, "t12-appr-propose-1",
                orderId, "REFUND_ONLY", "BUYER_REMORSE", itemId);
        String approvalId = approvalId(proposed);
        Map<String, Object> approvalRow = jdbcTemplate.queryForMap(
                "SELECT * FROM approval_requests WHERE id = ?", approvalId);
        assertEquals("CREATE_REFUND", approvalRow.get("action_type"));
        assertEquals("order", approvalRow.get("biz_type"));
        assertEquals(orderId, approvalRow.get("biz_id"));
        assertEquals(cs.id(), approvalRow.get("requester_user_id"));
        assertEquals("APPROVAL", approvalRow.get("approval_mode"));
        assertEquals(1, count("SELECT COUNT(*) FROM refunds WHERE approval_id = ? "
                + "AND refund_type = 'REFUND_ONLY' AND status = 'PENDING_APPROVAL' AND amount_cents = 3500",
                approvalId));
        Map<String, Object> refundState = jdbcTemplate.queryForMap(
                "SELECT id, status FROM refunds WHERE approval_id = ?", approvalId);
        String refundId = String.valueOf(refundState.get("id"));

        jdbcTemplate.update("UPDATE orders SET version = version + 1 WHERE id = ?", orderId);
        ResponseEntity<JsonNode> versionConflict = approve(approver, store, approvalId,
                "t12-appr-approve-version");
        assertEquals(409, versionConflict.getStatusCode().value(),
                String.valueOf(versionConflict.getBody()));
        assertEquals("VERSION_CONFLICT", versionConflict.getBody().path("code").asText());
        assertEquals("PENDING", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, approvalId));
        assertEquals("PENDING_APPROVAL", jdbcTemplate.queryForObject(
                "SELECT status FROM refunds WHERE id = ?", String.class, refundId));

        // Reject -> refund REJECTED; item becomes refundable again.
        ResponseEntity<JsonNode> rejected = reject(approver, store, approvalId,
                "t12-appr-reject-key", "不符合条件");
        assertEquals(200, rejected.getStatusCode().value(), String.valueOf(rejected.getBody()));
        assertEquals("REJECTED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, approvalId));
        assertEquals("REJECTED", jdbcTemplate.queryForObject(
                "SELECT status FROM refunds WHERE id = ?", String.class, refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REFUND_REJECTED' AND biz_id = ?", store, refundId));

        // Request revision -> CANCELLED with reason and re-application allowed.
        ResponseEntity<JsonNode> second = proposeRefund(cs, store, "t12-appr-propose-2",
                orderId, "REFUND_ONLY", "BUYER_REMORSE", itemId);
        String secondApproval = approvalId(second);
        String secondRefund = jdbcTemplate.queryForObject(
                "SELECT id FROM refunds WHERE approval_id = ?", String.class, secondApproval);
        ResponseEntity<JsonNode> revised = requestRevision(approver, store, secondApproval,
                "t12-appr-revise-key", "请补充信息");
        assertEquals(200, revised.getStatusCode().value(), String.valueOf(revised.getBody()));
        assertEquals("REVISION_REQUESTED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, secondApproval));
        Map<String, Object> revisedRefund = refundRow(secondRefund);
        assertEquals("CANCELLED", revisedRefund.get("status"));
        assertEquals("APPROVAL_REVISION_REQUESTED", revisedRefund.get("failure_reason"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REFUND_CANCELLED' AND biz_id = ?", store, secondRefund));

        // Approval cancel by requester via T11 -> refund CANCELLED.
        ResponseEntity<JsonNode> third = proposeRefund(cs, store, "t12-appr-propose-3",
                orderId, "REFUND_ONLY", "BUYER_REMORSE", itemId);
        String thirdApproval = approvalId(third);
        String thirdRefund = jdbcTemplate.queryForObject(
                "SELECT id FROM refunds WHERE approval_id = ?", String.class, thirdApproval);
        ResponseEntity<JsonNode> cancelled = cancelApproval(cs, store, thirdApproval,
                "t12-appr-cancel-key", "撤回申请");
        assertEquals(200, cancelled.getStatusCode().value(), String.valueOf(cancelled.getBody()));
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, thirdApproval));
        Map<String, Object> cancelledRefund = refundRow(thirdRefund);
        assertEquals("CANCELLED", cancelledRefund.get("status"));
        assertEquals("APPROVAL_CANCELLED", cancelledRefund.get("failure_reason"));

        // Approval expiry -> refund CANCELLED APPROVAL_EXPIRED.
        ResponseEntity<JsonNode> fourth = proposeRefund(cs, store, "t12-appr-propose-4",
                orderId, "REFUND_ONLY", "BUYER_REMORSE", itemId);
        String fourthApproval = approvalId(fourth);
        String fourthRefund = jdbcTemplate.queryForObject(
                "SELECT id FROM refunds WHERE approval_id = ?", String.class, fourthApproval);
        jdbcTemplate.update("UPDATE approval_requests SET expires_at = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1)), fourthApproval);
        assertTrue(approvalExpiryService.expireOne(fourthApproval,
                LocalDateTime.now(ZoneOffset.UTC)));
        assertEquals("EXPIRED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, fourthApproval));
        Map<String, Object> expiredRefund = refundRow(fourthRefund);
        assertEquals("CANCELLED", expiredRefund.get("status"));
        assertEquals("APPROVAL_EXPIRED", expiredRefund.get("failure_reason"));

        // Execution failure (phase 2) -> approval EXECUTION_FAILED and refund CANCELLED.
        ResponseEntity<JsonNode> fifth = proposeRefund(cs, store, "t12-appr-propose-5",
                orderId, "REFUND_ONLY", "BUYER_REMORSE", itemId);
        String fifthApproval = approvalId(fifth);
        String fifthRefund = jdbcTemplate.queryForObject(
                "SELECT id FROM refunds WHERE approval_id = ?", String.class, fifthApproval);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update("UPDATE approval_requests SET status = 'APPROVED', decided_by = ?, "
                        + "decided_at = ?, version = version + 1 WHERE id = ?",
                approver.id(), Timestamp.valueOf(now), fifthApproval);
        jdbcTemplate.update("UPDATE refunds SET status = 'APPROVED', version = version + 1 WHERE id = ?",
                fifthRefund);
        jdbcTemplate.update("UPDATE orders SET version = version + 1 WHERE id = ?", orderId);
        executionDispatcher.dispatch(fifthApproval, now);
        assertEquals("EXECUTION_FAILED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, fifthApproval));
        Map<String, Object> failedRefund = refundRow(fifthRefund);
        assertEquals("CANCELLED", failedRefund.get("status"));
        assertNotNull(failedRefund.get("failure_reason"));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'approval.execution_failed' AND aggregate_id = ?",
                store, fifthApproval));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REFUND_CANCELLED' AND biz_id = ?", store, fifthRefund));
        assertTrue(ops != null);
    }

    @Test
    void consumerRequestValidationWindowAndPaymentFields() {
        TestUser user = newUser("t12_valid");
        TestUser other = newUser("t12_valid_other");
        TwoItemOrder two = createPaidTwoItemOrder(user, "T12 Validate", 2500, 2000, 1, 10);
        String store = two.store();
        String orderId = two.orderId();
        assertEquals(5500L, two.payableCents());

        assertEquals(404, requestRefund(other, orderId, "t12-val-other-key", "REFUND_ONLY",
                "BUYER_REMORSE", null, two.item1Id()).getStatusCode().value());
        assertEquals(400, requestRefund(user, orderId, null, "REFUND_ONLY", "BUYER_REMORSE",
                null, two.item1Id()).getStatusCode().value());
        assertEquals(400, requestRefund(user, orderId, "t12-val-bad-type", "COMPENSATION",
                "BUYER_REMORSE", null, two.item1Id()).getStatusCode().value());
        assertEquals(400, requestRefund(user, orderId, "t12-val-bad-reason", "REFUND_ONLY",
                "NOT_A_REASON", null, two.item1Id()).getStatusCode().value());
        ResponseEntity<JsonNode> partialOnly = requestRefund(user, orderId, "t12-val-partial-only",
                "REFUND_ONLY", "BUYER_REMORSE", null, two.item1Id());
        assertEquals(422, partialOnly.getStatusCode().value());
        assertEquals("REFUND_NOT_ELIGIBLE", partialOnly.getBody().path("code").asText());
        ResponseEntity<JsonNode> returnOnPaid = requestRefund(user, orderId, "t12-val-return-paid",
                "RETURN_REFUND", "QUALITY_ISSUE", null, two.item1Id());
        assertEquals(422, returnOnPaid.getStatusCode().value());
        assertEquals("REFUND_NOT_ELIGIBLE", returnOnPaid.getBody().path("code").asText());
        ResponseEntity<JsonNode> unknownItem = requestRefund(user, orderId, "t12-val-unknown-item",
                "REFUND_ONLY", "BUYER_REMORSE", null, UuidV7.nextString());
        assertEquals(422, unknownItem.getStatusCode().value());
        assertEquals("REFUND_NOT_ELIGIBLE", unknownItem.getBody().path("code").asText());
        assertEquals(400, refundRequestRaw(user, orderId, "t12-val-missing-items",
                Map.of("refund_type", "REFUND_ONLY", "reason_code", "BUYER_REMORSE"))
                .getStatusCode().value());
        assertEquals(400, refundRequestRaw(user, orderId, "t12-val-bad-item",
                Map.of("refund_type", "REFUND_ONLY", "reason_code", "BUYER_REMORSE",
                        "items", java.util.List.of(Map.of("order_item_id", "bad"))))
                .getStatusCode().value());
        assertEquals(400, requestRefund(user, orderId, "t12-val-long-text", "REFUND_ONLY",
                "BUYER_REMORSE", "x".repeat(513), two.item1Id(), two.item2Id())
                .getStatusCode().value());

        ResponseEntity<JsonNode> full = requestRefund(user, orderId, "t12-val-full-key",
                "REFUND_ONLY", "BUYER_REMORSE", null, two.item1Id(), two.item2Id());
        assertEquals(202, full.getStatusCode().value(), String.valueOf(full.getBody()));
        JsonNode fullRefund = full.getBody().path("data");
        assertEquals(5500L, fullRefund.path("amount_cents").asLong());
        assertEquals(4500L, fullRefund.path("item_refund_cents").asLong());
        assertEquals(1000L, fullRefund.path("freight_refund_cents").asLong());
        assertEquals(2, fullRefund.path("items").size());
        assertEquals(2, count("SELECT COUNT(*) FROM refund_items WHERE refund_id = ?",
                fullRefund.path("id").asText()));

        // Return window expired: delivered 8 days ago with return_window_days=7.
        TestUser windowUser = newUser("t12_window");
        ShippedSetup shipped = createShippedOrder(windowUser, "T12 Window", 2500, 1, 10);
        setRefundConfig(shipped.store(), 7, 10000);
        Instant deliveredAt = Instant.now().plusSeconds(10).truncatedTo(ChronoUnit.MILLIS);
        assertEquals(200, deliverViaCallback(shipped, deliveredAt).getStatusCode().value());
        String itemId = firstOrderItemId(shipped.order().orderId());
        jdbcTemplate.update("UPDATE orders SET delivered_at = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).minusDays(8)),
                shipped.order().orderId());
        ResponseEntity<JsonNode> expired = requestRefund(windowUser, shipped.order().orderId(),
                "t12-window-key", "RETURN_REFUND", "QUALITY_ISSUE", null, itemId);
        assertEquals(422, expired.getStatusCode().value());
        assertEquals("REFUND_NOT_ELIGIBLE", expired.getBody().path("code").asText());
        JsonNode windowDetail = ownerOrder(windowUser, shipped.order().orderId())
                .getBody().path("data");
        assertFalse(windowDetail.path("refund_eligible").asBoolean());
        assertNotNull(windowDetail.path("refund_window_ends_at"));
        assertEquals(0, windowDetail.path("refundable_items").size());

        // Duplicate active item rejected, other item allowed; cancel syncs approval and frees item.
        TestUser dupUser = newUser("t12_dup");
        ShippedSetup dupShip = createShippedOrder(dupUser, "T12 Dup", 2500, 1, 10);
        setRefundConfig(dupShip.store(), 7, 10000);
        assertEquals(200, deliverViaCallback(dupShip,
                Instant.now().plusSeconds(12).truncatedTo(ChronoUnit.MILLIS)).getStatusCode().value());
        String dupItemId = firstOrderItemId(dupShip.order().orderId());
        ResponseEntity<JsonNode> firstDup = requestRefund(dupUser, dupShip.order().orderId(),
                "t12-dup-key-1", "RETURN_REFUND", "QUALITY_ISSUE", null, dupItemId);
        assertEquals(202, firstDup.getStatusCode().value());
        String dupRefundId = firstDup.getBody().path("data").path("id").asText();
        String dupApprovalId = firstDup.getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> secondDup = requestRefund(dupUser, dupShip.order().orderId(),
                "t12-dup-key-2", "RETURN_REFUND", "QUALITY_ISSUE", null, dupItemId);
        assertEquals(422, secondDup.getStatusCode().value());
        assertEquals("REFUND_NOT_ELIGIBLE", secondDup.getBody().path("code").asText());

        ResponseEntity<JsonNode> cancelled = cancelRefund(dupUser, dupRefundId,
                "t12-dup-cancel-key");
        assertEquals(200, cancelled.getStatusCode().value(), String.valueOf(cancelled.getBody()));
        assertEquals("CANCELLED", cancelled.getBody().path("data").path("status").asText());
        assertEquals("USER_CANCELLED",
                cancelled.getBody().path("data").path("failure_reason").asText());
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM approval_requests WHERE id = ?", String.class, dupApprovalId));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_events WHERE approval_id = ? "
                + "AND event_type = 'CANCELLED'", dupApprovalId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'APPROVAL_CANCELLED' AND biz_id = ?", dupShip.store(), dupApprovalId));
        ResponseEntity<JsonNode> afterCancel = requestRefund(dupUser, dupShip.order().orderId(),
                "t12-dup-key-3", "RETURN_REFUND", "QUALITY_ISSUE", null, dupItemId);
        assertEquals(202, afterCancel.getStatusCode().value(),
                String.valueOf(afterCancel.getBody()));
    }

    @Test
    void cancelAwaitingReturnBeforeShipmentAndInspectionFail() {
        TestUser user = newUser("t12_return_fail");
        ShippedSetup shipped = createShippedOrder(user, "T12 Return Fail", 2500, 1, 10);
        setRefundConfig(shipped.store(), 7, 10000);
        String store = shipped.store();
        String orderId = shipped.order().orderId();
        String itemId = firstOrderItemId(orderId);
        TestUser ops = newOpsUser(store, "OPS", "t12_rf_ops");
        TestUser approver = newOpsUser(store, "APPROVER", "t12_rf_approver");
        TestUser cs = newOpsUser(store, "CS", "t12_rf_cs");
        assertEquals(200, deliverViaCallback(shipped,
                Instant.now().plusSeconds(15).truncatedTo(ChronoUnit.MILLIS)).getStatusCode().value());

        // Cancel AWAITING_RETURN before return shipment.
        ResponseEntity<JsonNode> reqCancel = requestRefund(user, orderId, "t12-rf-cancel-req",
                "RETURN_REFUND", "QUALITY_ISSUE", null, itemId);
        String refundCancel = reqCancel.getBody().path("data").path("id").asText();
        String approvalCancel = reqCancel.getBody().path("data").path("approval_id").asText();
        assertEquals(200, approve(approver, store, approvalCancel, "t12-rf-cancel-approve")
                .getStatusCode().value());
        assertEquals("AWAITING_RETURN", refundRow(refundCancel).get("status"));
        ResponseEntity<JsonNode> cancelled = cancelRefund(user, refundCancel,
                "t12-rf-cancel-key");
        assertEquals(200, cancelled.getStatusCode().value(), String.valueOf(cancelled.getBody()));
        assertEquals("CANCELLED", cancelled.getBody().path("data").path("status").asText());
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM return_orders WHERE refund_id = ?", String.class, refundCancel));

        // Inspection FAIL: no restock, no adapter/payment refund, terminal FAILED.
        ResponseEntity<JsonNode> reqFail = requestRefund(user, orderId, "t12-rf-fail-req",
                "RETURN_REFUND", "QUALITY_ISSUE", null, itemId);
        String refundFail = reqFail.getBody().path("data").path("id").asText();
        String approvalFail = reqFail.getBody().path("data").path("approval_id").asText();
        assertEquals(200, approve(approver, store, approvalFail, "t12-rf-fail-approve")
                .getStatusCode().value());
        assertEquals(200, submitReturnShipment(user, refundFail, "t12-rf-fail-ship-key-1",
                "RET-FAIL-1").getStatusCode().value());
        assertEquals(200, opsReturnReceived(cs, store, refundFail, "t12-rf-fail-recv-key")
                .getStatusCode().value());
        assertEquals(9L, inventoryOnHand(store, shipped.product().skuId()));
        ResponseEntity<JsonNode> failed = opsInspection(ops, store, refundFail,
                "t12-rf-fail-insp-key", "FAIL", "  商品损坏  ", Map.of("reason", "damaged"));
        assertEquals(200, failed.getStatusCode().value(), String.valueOf(failed.getBody()));
        JsonNode failedData = failed.getBody().path("data");
        assertEquals("FAILED", failedData.path("status").asText());
        assertEquals("商品损坏", failedData.path("failure_reason").asText());
        assertEquals("FAILED", failedData.path("return_order").path("status").asText());
        assertEquals("FAIL", failedData.path("return_order").path("inspection_result").asText());
        assertEquals("商品损坏", failedData.path("return_order").path("notes").asText());
        assertEquals(9L, inventoryOnHand(store, shipped.product().skuId()));
        assertEquals(0, refundRestockLogs(refundFail));
        assertEquals(null, refundRow(refundFail).get("payment_refund_no"));
        assertEquals(0, count("SELECT COUNT(*) FROM return_orders WHERE refund_id = ? "
                + "AND status = 'PASSED'", refundFail));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'return.inspection.updated' AND aggregate_id = "
                + "(SELECT id FROM return_orders WHERE refund_id = ?)", store, refundFail));
        JsonNode detailAfterFail = ownerOrder(user, orderId).getBody().path("data");
        assertEquals(3500L, detailAfterFail.path("refundable_cents").asLong());
        assertEquals(1, detailAfterFail.path("refundable_items").size());
        assertEquals(itemId, detailAfterFail.path("refundable_items").get(0).path("order_item_id")
                .asText());
        ResponseEntity<JsonNode> canRetry = requestRefund(user, orderId, "t12-rf-fail-req-2",
                "RETURN_REFUND", "QUALITY_ISSUE", null, itemId);
        assertEquals(202, canRetry.getStatusCode().value(), String.valueOf(canRetry.getBody()));
    }

    @Test
    void manualCloseAndOpsQueryPermissions() {
        TestUser user = newUser("t12_manual");
        PaidSetup paid = createPaidOrder(user, "T12 Manual", 2500, 1, 10);
        String store = paid.store();
        String orderId = paid.order().orderId();
        String itemId = firstOrderItemId(orderId);
        TestUser ops = newOpsUser(store, "OPS", "t12_manual_ops");
        TestUser cs = newOpsUser(store, "CS", "t12_manual_cs");
        TestUser approver = newOpsUser(store, "APPROVER", "t12_manual_approver");
        String foreignStore = newStore("T12 Other Store");
        TestUser otherStoreOps = newOpsUser(foreignStore, "STORE_ADMIN",
                "t12_manual_foreign");
        TestUser outsider = newUser("t12_manual_outsider");

        ResponseEntity<JsonNode> pendingReq = requestRefund(user, orderId, "t12-manual-pending",
                "REFUND_ONLY", "BUYER_REMORSE", null, itemId);
        String pendingRefund = pendingReq.getBody().path("data").path("id").asText();
        assertEquals(409, opsManualClose(approver, store, pendingRefund,
                "t12-manual-pending-close", "关闭").getStatusCode().value());
        assertEquals("REFUND_STATE_CONFLICT",
                opsManualClose(approver, store, pendingRefund, "t12-manual-pending-close-2", "关闭")
                        .getBody().path("code").asText());
        assertEquals(200, cancelRefund(user, pendingRefund, "t12-manual-cancel-pending")
                .getStatusCode().value());

        ResponseEntity<JsonNode> refundable = requestRefund(user, orderId, "t12-manual-req",
                "REFUND_ONLY", "BUYER_REMORSE", null, itemId);
        String refundId = refundable.getBody().path("data").path("id").asText();
        String approvalId = refundable.getBody().path("data").path("approval_id").asText();
        assertEquals(200, approve(approver, store, approvalId, "t12-manual-approve")
                .getStatusCode().value());
        assertEquals("REFUNDING", refundRow(refundId).get("status"));
        assertEquals(403, opsManualClose(cs, store, refundId, "t12-manual-cs-key", "关闭")
                .getStatusCode().value());
        assertEquals(400, opsManualClose(approver, store, refundId, "t12-manual-blank-key", "   ")
                .getStatusCode().value());
        assertEquals(400, opsPost(approver, store,
                "/api/ops/refunds/" + refundId + "/manual-close", null,
                Map.of("reason", "无key")).getStatusCode().value());
        ResponseEntity<JsonNode> closed = opsManualClose(approver, store, refundId,
                "t12-manual-close-key", "  人工关闭  ");
        assertEquals(200, closed.getStatusCode().value(), String.valueOf(closed.getBody()));
        JsonNode closedData = closed.getBody().path("data");
        assertEquals("FAILED", closedData.path("status").asText());
        assertEquals("人工关闭", closedData.path("failure_reason").asText());
        assertEquals(3500L, closedData.path("amount_cents").asLong());
        Map<String, Object> orderRow = jdbcTemplate.queryForMap(
                "SELECT status, refunded_cents FROM orders WHERE id = ?", orderId);
        assertEquals("PAID", orderRow.get("status"));
        assertEquals(0L, ((Number) orderRow.get("refunded_cents")).longValue());
        assertEquals(9L, inventoryOnHand(store, paid.product().skuId()));
        assertEquals(0, refundRestockLogs(refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REFUND_MANUAL_CLOSED' AND biz_id = ?", store, refundId));
        ResponseEntity<JsonNode> closedAgain = opsManualClose(approver, store, refundId,
                "t12-manual-close-key-2", "再次关闭");
        assertEquals(200, closedAgain.getStatusCode().value());
        assertEquals("FAILED", closedAgain.getBody().path("data").path("status").asText());
        assertEquals("FAILED", refundRow(refundId).get("status"));
        assertEquals(3500L, ((Number) refundRow(refundId).get("amount_cents")).longValue());
        assertEquals(2, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REFUND_MANUAL_CLOSED' AND biz_id = ?", store, refundId));
        assertEquals(200, opsManualClose(approver, store, refundId, "t12-manual-close-key-2",
                "再次关闭").getStatusCode().value());

        // Ops list/get permissions and filters.
        ResponseEntity<JsonNode> list = listOpsRefunds(cs, store,
                "?status=FAILED&refund_type=REFUND_ONLY&sort=created_at&page=1&page_size=1");
        assertEquals(200, list.getStatusCode().value(), String.valueOf(list.getBody()));
        assertEquals(1, list.getBody().path("data").path("total").asInt());
        assertEquals(1, list.getBody().path("data").path("items").size());
        assertEquals(1, list.getBody().path("data").path("page").asInt());
        assertEquals(1, list.getBody().path("data").path("page_size").asInt());
        ResponseEntity<JsonNode> get = getOpsRefund(cs, store, refundId);
        assertEquals(200, get.getStatusCode().value(), String.valueOf(get.getBody()));
        assertEquals(1, get.getBody().path("data").path("items").size());
        assertEquals(400, listOpsRefunds(cs, store, "?sort=updated_at").getStatusCode().value());
        assertEquals(400, listOpsRefunds(cs, store, "?status=UNKNOWN").getStatusCode().value());
        assertEquals(400, listOpsRefunds(cs, store, "?refund_type=UNKNOWN").getStatusCode().value());
        assertEquals(400, listOpsRefunds(cs, store, "?page=0").getStatusCode().value());
        assertEquals(400, listOpsRefunds(cs, store, "?page_size=101").getStatusCode().value());
        ResponseEntity<JsonNode> crossList = listOpsRefunds(otherStoreOps, foreignStore,
                "?status=FAILED");
        assertEquals(200, crossList.getStatusCode().value(),
                String.valueOf(crossList.getBody()));
        assertEquals(0, crossList.getBody().path("data").path("total").asInt());
        ResponseEntity<JsonNode> crossGet = getOpsRefund(otherStoreOps, foreignStore, refundId);
        assertEquals(403, crossGet.getStatusCode().value());
        assertEquals("CROSS_STORE_ACCESS", crossGet.getBody().path("code").asText());
        assertTrue(count("SELECT COUNT(*) FROM audit_logs WHERE action = 'CROSS_STORE_ACCESS_DENIED' "
                + "AND actor_id = ?", otherStoreOps.id()) >= 1);
        assertEquals(403, getOpsRefund(outsider, store, refundId).getStatusCode().value());
        assertEquals(403, TestHttpSupport.get(restTemplate, url("/api/ops/refunds"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), cs.token(), null, null))
                .getStatusCode().value());
        assertEquals(401, TestHttpSupport.get(restTemplate, url("/api/ops/refunds"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, store))
                .getStatusCode().value());
        assertEquals(404, getOwnerRefund(user, UuidV7.nextString()).getStatusCode().value());
        assertEquals(404, getOwnerRefund(newUser("t12_manual_other"), refundId)
                .getStatusCode().value());
        assertTrue(ops != null);
    }

    private boolean executorAvailable(JsonNode actions, String actionType) {
        for (JsonNode action : actions) {
            String type = action.path("action_type").asText(action.path("actionType").asText());
            if (actionType.equals(type)) {
                return action.path("executor_available").asBoolean(
                        action.path("executorAvailable").asBoolean());
            }
        }
        return false;
    }
}
