package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.RefundTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RefundCallbackSecurityIT extends RefundTestBase {

    @Test
    void signatureWindowValidationUnknownAndCrossCallbackIds() throws Exception {
        TestUser user = newUser("t12_cb_sec");
        PaidSetup paid = createPaidOrder(user, "T12 Cb Sec", 2500, 1, 10);
        String store = paid.store();
        String orderId = paid.order().orderId();
        String itemId = firstOrderItemId(orderId);
        TestUser approver = newOpsUser(store, "APPROVER", "t12_cb_sec_appr");
        ResponseEntity<JsonNode> req = requestRefund(user, orderId, "t12-cb-sec-req",
                "REFUND_ONLY", "BUYER_REMORSE", null, itemId);
        String refundId = req.getBody().path("data").path("id").asText();
        String approvalId = req.getBody().path("data").path("approval_id").asText();
        assertEquals(200, approve(approver, store, approvalId, "t12-cb-sec-approve")
                .getStatusCode().value());
        String paymentRefundNo = String.valueOf(refundRow(refundId).get("payment_refund_no"));

        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String callbackId = "t12-cb-sec-" + UuidV7.nextString();
        Map<String, Object> envelope = refundCallbackEnvelope(callbackId, "refund.succeeded",
                refundId, orderId, 3500, paymentRefundNo, "EXT-SEC-1", null, Instant.now());
        String raw = objectMapper.writeValueAsString(envelope);
        String validSig = hmacHex(TEST_MOCK_SECRET, timestamp + "." + callbackId + "." + raw);

        ResponseEntity<JsonNode> badSig = sendCallbackRawBody("mock", callbackId, timestamp,
                raw.getBytes(StandardCharsets.UTF_8), "deadbeef");
        assertEquals(401, badSig.getStatusCode().value(), String.valueOf(badSig.getBody()));
        assertEquals("WEBHOOK_SIGNATURE_INVALID", badSig.getBody().path("code").asText());

        String tamperedRaw = raw.replace("3500", "1");
        ResponseEntity<JsonNode> tampered = sendCallbackRawBody("mock", callbackId, timestamp,
                tamperedRaw.getBytes(StandardCharsets.UTF_8), validSig);
        assertEquals(401, tampered.getStatusCode().value());
        assertEquals("WEBHOOK_SIGNATURE_INVALID", tampered.getBody().path("code").asText());

        assertEquals(401, sendCallbackRawBody("mock", null, timestamp,
                raw.getBytes(StandardCharsets.UTF_8), validSig).getStatusCode().value());
        assertEquals(401, sendCallbackRawBody("mock", callbackId, null,
                raw.getBytes(StandardCharsets.UTF_8), validSig).getStatusCode().value());
        assertEquals(401, sendCallbackRawBody("mock", callbackId, timestamp,
                raw.getBytes(StandardCharsets.UTF_8), null).getStatusCode().value());

        String badTs = "not-a-timestamp";
        assertEquals(401, sendCallbackRawBody("mock", callbackId, badTs,
                raw.getBytes(StandardCharsets.UTF_8),
                hmacHex(TEST_MOCK_SECRET, badTs + "." + callbackId + "." + raw))
                .getStatusCode().value());
        String expiredTs = String.valueOf(Instant.now().minusSeconds(600).getEpochSecond());
        ResponseEntity<JsonNode> expired = sendCallbackRawBody("mock", callbackId, expiredTs,
                raw.getBytes(StandardCharsets.UTF_8),
                hmacHex(TEST_MOCK_SECRET, expiredTs + "." + callbackId + "." + raw));
        assertEquals(401, expired.getStatusCode().value());
        assertEquals("WEBHOOK_SIGNATURE_INVALID", expired.getBody().path("code").asText());
        String futureTs = String.valueOf(Instant.now().plusSeconds(600).getEpochSecond());
        assertEquals(401, sendCallbackRawBody("mock", callbackId, futureTs,
                raw.getBytes(StandardCharsets.UTF_8),
                hmacHex(TEST_MOCK_SECRET, futureTs + "." + callbackId + "." + raw))
                .getStatusCode().value());

        // Unknown provider / structure / unknown order / refund / refund-order mismatch -> 400.
        assertEquals(400, sendCallbackRawBody("alipay", callbackId, timestamp,
                raw.getBytes(StandardCharsets.UTF_8), validSig).getStatusCode().value());
        String malformed = "{broken";
        assertEquals(400, sendCallbackRawBody("mock", callbackId, timestamp,
                malformed.getBytes(StandardCharsets.UTF_8),
                hmacHex(TEST_MOCK_SECRET, timestamp + "." + callbackId + "." + malformed))
                .getStatusCode().value());
        String empty = "{}";
        assertEquals(400, sendCallbackRawBody("mock", callbackId, timestamp,
                empty.getBytes(StandardCharsets.UTF_8),
                hmacHex(TEST_MOCK_SECRET, timestamp + "." + callbackId + "." + empty))
                .getStatusCode().value());

        Map<String, Object> unknownEvent = refundCallbackEnvelope("t12-unk-ev-" + UuidV7.nextString(),
                "refund.created", refundId, orderId, 3500, paymentRefundNo, null, null, null);
        assertEquals(400, sendRefundCallbackBody(
                unknownEvent.get("event_id").toString(), unknownEvent).getStatusCode().value());

        Map<String, Object> providerMismatch = new java.util.LinkedHashMap<>(envelope);
        providerMismatch.put("provider", "other");
        assertEquals(400, sendRefundCallbackBody(callbackId, providerMismatch).getStatusCode().value());

        Map<String, Object> missingRefundId = new java.util.LinkedHashMap<>(envelope);
        Map<String, Object> payloadNoRefund = new java.util.LinkedHashMap<>(
                (Map<String, Object>) envelope.get("payload"));
        payloadNoRefund.remove("refund_id");
        missingRefundId.put("payload", payloadNoRefund);
        assertEquals(400, sendRefundCallbackBody(callbackId, missingRefundId).getStatusCode().value());

        Map<String, Object> badRefundUuid = new java.util.LinkedHashMap<>(envelope);
        Map<String, Object> payloadBadUuid = new java.util.LinkedHashMap<>(
                (Map<String, Object>) envelope.get("payload"));
        payloadBadUuid.put("refund_id", "not-a-uuid");
        badRefundUuid.put("payload", payloadBadUuid);
        assertEquals(400, sendRefundCallbackBody(callbackId, badRefundUuid).getStatusCode().value());

        Map<String, Object> missingNo = new java.util.LinkedHashMap<>(envelope);
        Map<String, Object> payloadNoNo = new java.util.LinkedHashMap<>(
                (Map<String, Object>) envelope.get("payload"));
        payloadNoNo.remove("payment_refund_no");
        missingNo.put("payload", payloadNoNo);
        assertEquals(400, sendRefundCallbackBody(callbackId, missingNo).getStatusCode().value());

        Map<String, Object> negativeAmount = new java.util.LinkedHashMap<>(envelope);
        Map<String, Object> payloadNeg = new java.util.LinkedHashMap<>(
                (Map<String, Object>) envelope.get("payload"));
        payloadNeg.put("amount_cents", -1);
        negativeAmount.put("payload", payloadNeg);
        assertEquals(400, sendRefundCallbackBody(callbackId, negativeAmount).getStatusCode().value());

        Map<String, Object> unknownOrder = refundCallbackEnvelope(
                "t12-unk-order-" + UuidV7.nextString(), "refund.succeeded", refundId,
                UuidV7.nextString(), 3500, paymentRefundNo, null, null, null);
        assertEquals(400, sendRefundCallbackBody(
                unknownOrder.get("event_id").toString(), unknownOrder).getStatusCode().value());
        Map<String, Object> unknownRefund = refundCallbackEnvelope(
                "t12-unk-refund-" + UuidV7.nextString(), "refund.succeeded", UuidV7.nextString(),
                orderId, 3500, paymentRefundNo, null, null, null);
        assertEquals(400, sendRefundCallbackBody(
                unknownRefund.get("event_id").toString(), unknownRefund).getStatusCode().value());

        // Refund id belonging to a different order -> 400.
        TestUser userB = newUser("t12_cb_sec_b");
        PaidSetup paidB = createPaidOrder(userB, "T12 Cb Sec B", 2100, 1, 10);
        TestUser approverB = newOpsUser(paidB.store(), "APPROVER", "t12_cb_sec_b_appr");
        ResponseEntity<JsonNode> reqB = requestRefund(userB, paidB.order().orderId(),
                "t12-cb-sec-req-b", "REFUND_ONLY", "BUYER_REMORSE", null,
                firstOrderItemId(paidB.order().orderId()));
        String refundB = reqB.getBody().path("data").path("id").asText();
        Map<String, Object> mismatch = refundCallbackEnvelope(
                "t12-mismatch-" + UuidV7.nextString(), "refund.succeeded", refundB, orderId, 3500,
                paymentRefundNo, null, null, null);
        assertEquals(400, sendRefundCallbackBody(
                mismatch.get("event_id").toString(), mismatch).getStatusCode().value());
        assertEquals("REFUNDING", refundRow(refundId).get("status"));
        assertEquals(9L, inventoryOnHand(store, paid.product().skuId()));
        assertNull(refundRow(refundId).get("callback_id"));
        assertEquals(200, cancelRefund(userB, refundB, "t12-cb-cancel-b").getStatusCode().value());

        // Cross payment -> refund callback id reuse: payment callback id used for refund callback.
        Object paymentCallbackId = paymentRow(orderId).get("callback_id");
        assertEquals(400, sendCallback(signRefundCallback(paymentCallbackId.toString(),
                "refund.succeeded", refundId, orderId, 3500, paymentRefundNo, null, null,
                Instant.now(), Instant.now())).getStatusCode().value());
        assertEquals("REFUNDING", refundRow(refundId).get("status"));

        // First valid refund success; then cross refund/refund reuse and reverse payment/refund reuse.
        String successCbId = "t12-cb-sec-success-" + UuidV7.nextString();
        ResponseEntity<JsonNode> ok = sendCallback(signRefundCallback(successCbId,
                "refund.succeeded", refundId, orderId, 3500, paymentRefundNo, "EXT-SEC-OK", null,
                Instant.now(), Instant.now()));
        assertEquals(200, ok.getStatusCode().value(), String.valueOf(ok.getBody()));
        assertEquals("PROCESSED", ok.getBody().path("data").path("outcome").asText());

        ResponseEntity<JsonNode> reqB2 = requestRefund(userB, paidB.order().orderId(),
                "t12-cb-sec-req-b2", "REFUND_ONLY", "BUYER_REMORSE", null,
                firstOrderItemId(paidB.order().orderId()));
        assertEquals(202, reqB2.getStatusCode().value(), String.valueOf(reqB2.getBody()));

        // Another refund reusing success callback id -> 400 without state change.
        String refundB2 = reqB2.getBody().path("data").path("id").asText();
        String approvalB2 = reqB2.getBody().path("data").path("approval_id").asText();
        assertEquals(200, approve(approverB, paidB.store(), approvalB2, "t12-cb-sec-approve-b2")
                .getStatusCode().value());
        String noB2 = String.valueOf(refundRow(refundB2).get("payment_refund_no"));
        ResponseEntity<JsonNode> reuseRefund = sendCallback(signRefundCallback(successCbId,
                "refund.succeeded", refundB2, paidB.order().orderId(), 3100, noB2, null, null,
                Instant.now(), Instant.now()));
        assertEquals(400, reuseRefund.getStatusCode().value(),
                String.valueOf(reuseRefund.getBody()));
        assertEquals("VALIDATION_ERROR", reuseRefund.getBody().path("code").asText());
        assertEquals("REFUNDING", refundRow(refundB2).get("status"));

        // Reverse: payment callback reusing refund callback id -> 400.
        TestUser payUser = newUser("t12_cb_sec_pay");
        PaymentSetup pendingPay = setUpPayment(payUser, "T12 Cb Sec Pay", 2200, 1, 10);
        assertEquals(200, payOrder(payUser, pendingPay.order().orderId(), "t12-cb-pay-key")
                .getStatusCode().value());
        SignedCallback crossPayment = signedCallback(successCbId, "payment.succeeded",
                callbackPayload(pendingPay.order(), 1, pendingPay.order().payableCents()),
                Instant.now());
        ResponseEntity<JsonNode> crossResp = sendCallback(crossPayment);
        assertEquals(400, crossResp.getStatusCode().value(), String.valueOf(crossResp.getBody()));
        assertEquals("VALIDATION_ERROR", crossResp.getBody().path("code").asText());
        assertEquals("PENDING_PAYMENT", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, pendingPay.order().orderId()));
        assertEquals("PENDING", paymentRow(pendingPay.order().orderId()).get("status"));
    }

    @Test
    void businessExceptionsFailureLifecycleAndDuplicate() {
        TestUser user = newUser("t12_cb_biz");
        PaidSetup paid = createPaidOrder(user, "T12 Cb Biz", 2500, 1, 10);
        String store = paid.store();
        String orderId = paid.order().orderId();
        String itemId = firstOrderItemId(orderId);
        TestUser approver = newOpsUser(store, "APPROVER", "t12_cb_biz_appr");
        ResponseEntity<JsonNode> req = requestRefund(user, orderId, "t12-cb-biz-req",
                "REFUND_ONLY", "BUYER_REMORSE", null, itemId);
        String refundId = req.getBody().path("data").path("id").asText();
        String approvalId = req.getBody().path("data").path("approval_id").asText();
        assertEquals(200, approve(approver, store, approvalId, "t12-cb-biz-approve")
                .getStatusCode().value());
        String paymentRefundNo = String.valueOf(refundRow(refundId).get("payment_refund_no"));

        ResponseEntity<JsonNode> wrongAmount = sendCallback(signRefundCallback(
                "t12-cb-amt-" + UuidV7.nextString(), "refund.succeeded", refundId, orderId, 1,
                paymentRefundNo, null, null, null, Instant.now()));
        assertEquals(200, wrongAmount.getStatusCode().value());
        JsonNode wrongAck = wrongAmount.getBody().path("data");
        assertEquals("REFUND_EXCEPTION", wrongAck.path("outcome").asText());
        assertFalse(wrongAck.path("duplicate").asBoolean());
        assertEquals(refundId, wrongAck.path("refund_id").asText());
        assertEquals("REFUNDING", wrongAck.path("refund_status").asText());
        assertEquals("PAID", wrongAck.path("order_status").asText());
        assertTrue(wrongAck.path("reason").asText().contains("AMOUNT_MISMATCH"));
        assertEquals("REFUNDING", refundRow(refundId).get("status"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REFUND_CALLBACK_EXCEPTION'", store));

        ResponseEntity<JsonNode> wrongNo = sendCallback(signRefundCallback(
                "t12-cb-no-" + UuidV7.nextString(), "refund.succeeded", refundId, orderId, 3500,
                "OTHER-REFUND-NO", null, null, null, Instant.now()));
        assertEquals("REFUND_EXCEPTION", wrongNo.getBody().path("data").path("outcome").asText());
        assertEquals("REFUNDING", refundRow(refundId).get("status"));

        String failCbId = "t12-cb-fail-" + UuidV7.nextString();
        SignedCallback failCb = signRefundCallback(failCbId, "refund.failed", refundId, orderId,
                3500, paymentRefundNo, null, "BANK_REJECTED", null, Instant.now());
        ResponseEntity<JsonNode> failed = sendCallback(failCb);
        assertEquals(200, failed.getStatusCode().value(), String.valueOf(failed.getBody()));
        JsonNode failAck = failed.getBody().path("data");
        assertEquals("PROCESSED", failAck.path("outcome").asText());
        assertEquals("FAILED", failAck.path("refund_status").asText());
        assertEquals("PAID", failAck.path("order_status").asText());
        Map<String, Object> failedRow = refundRow(refundId);
        assertEquals("FAILED", failedRow.get("status"));
        assertEquals("BANK_REJECTED", failedRow.get("failure_reason"));
        assertEquals(failCbId, failedRow.get("callback_id"));
        assertEquals(paymentRefundNo, failedRow.get("payment_refund_no"));
        assertEquals("PAID", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, orderId));
        assertEquals(0L, ((Number) jdbcTemplate.queryForMap(
                "SELECT refunded_cents FROM orders WHERE id = ?", orderId).get("refunded_cents"))
                .longValue());
        assertEquals(9L, inventoryOnHand(store, paid.product().skuId()));
        assertEquals(0, refundRestockLogs(refundId));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'refund.failed' AND aggregate_id = ?", store, refundId));
        Map<String, Object> failPayload = jdbcTemplate.queryForMap(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.refund_id')) AS refund_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.order_id')) AS order_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.failure_reason')) AS failure_reason "
                        + "FROM outbox_events WHERE store_id = ? AND event_type = 'refund.failed' "
                        + "AND aggregate_id = ?", store, refundId);
        assertEquals(refundId, failPayload.get("refund_id"));
        assertEquals(orderId, failPayload.get("order_id"));
        assertEquals("BANK_REJECTED", failPayload.get("failure_reason"));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'REFUND_FAILED' AND biz_id = ?", store, refundId));

        ResponseEntity<JsonNode> duplicateFail = sendCallback(failCb);
        assertEquals(200, duplicateFail.getStatusCode().value());
        assertTrue(duplicateFail.getBody().path("data").path("duplicate").asBoolean());
        assertEquals("DUPLICATE", duplicateFail.getBody().path("data").path("outcome").asText());
        assertEquals("FAILED", duplicateFail.getBody().path("data").path("refund_status").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'refund.failed' AND aggregate_id = ?", store, refundId));

        ResponseEntity<JsonNode> lateSuccess = sendCallback(signRefundCallback(
                "t12-cb-late-" + UuidV7.nextString(), "refund.succeeded", refundId, orderId, 3500,
                paymentRefundNo, null, null, null, Instant.now()));
        assertEquals("REFUND_EXCEPTION", lateSuccess.getBody().path("data").path("outcome").asText());
        assertEquals("FAILED", lateSuccess.getBody().path("data").path("refund_status").asText());
        assertEquals("FAILED", refundRow(refundId).get("status"));
    }
}
