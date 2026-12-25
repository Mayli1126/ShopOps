package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.PaymentTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaymentCallbackSecurityIT extends PaymentTestBase {

    @Test
    void signatureTimestampValidationAndUnknownInputsAreRejectedWithoutStateChange() {
        TestUser user = newUser("cb_sec");
        PaymentSetup s = setUpPayment(user, "Callback Security", 2000, 1, 10);
        payOrder(user, s.order().orderId(), "cbsec-pay-key-1");
        String paymentId = paymentRow(s.order().orderId()).get("id").toString();

        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String callbackId = "cb-sec-" + UuidV7.nextString();
        Map<String, Object> payload = callbackPayload(s.order(), 1, s.order().payableCents());
        payload.put("payment_id", paymentId);
        SignedCallback valid = signedCallback(callbackId, "payment.succeeded", payload, Instant.now());

        // invalid signature
        ResponseEntity<JsonNode> badSig = sendCallbackRawBody("mock", valid.callbackId(),
                valid.timestamp(), valid.rawBody().getBytes(StandardCharsets.UTF_8), "deadbeef");
        assertEquals(401, badSig.getStatusCode().value(), String.valueOf(badSig.getBody()));
        assertEquals("WEBHOOK_SIGNATURE_INVALID", badSig.getBody().path("code").asText());

        // raw-body tamper: signature was computed over original body
        String tamperedRaw = valid.rawBody().replace("\"amount_cents\":" + s.order().payableCents(),
                "\"amount_cents\":1");
        ResponseEntity<JsonNode> tampered = sendCallbackRawBody("mock", valid.callbackId(),
                valid.timestamp(), tamperedRaw.getBytes(StandardCharsets.UTF_8), valid.signature());
        assertEquals(401, tampered.getStatusCode().value());
        assertEquals("WEBHOOK_SIGNATURE_INVALID", tampered.getBody().path("code").asText());

        // missing headers
        assertEquals(401, sendCallbackRawBody("mock", null, valid.timestamp(),
                valid.rawBody().getBytes(StandardCharsets.UTF_8), valid.signature()).getStatusCode().value());
        assertEquals(401, sendCallbackRawBody("mock", valid.callbackId(), null,
                valid.rawBody().getBytes(StandardCharsets.UTF_8), valid.signature()).getStatusCode().value());
        assertEquals(401, sendCallbackRawBody("mock", valid.callbackId(), valid.timestamp(),
                valid.rawBody().getBytes(StandardCharsets.UTF_8), null).getStatusCode().value());

        // timestamp outside payment_callback_window_minutes (5)
        SignedCallback expired = signedCallback("cb-old-" + UuidV7.nextString(), "payment.succeeded",
                payload, Instant.now().minusSeconds(10 * 60));
        ResponseEntity<JsonNode> oldResponse = sendCallback(expired);
        assertEquals(401, oldResponse.getStatusCode().value(), String.valueOf(oldResponse.getBody()));
        assertEquals("WEBHOOK_SIGNATURE_INVALID", oldResponse.getBody().path("code").asText());
        SignedCallback future = signedCallback("cb-future-" + UuidV7.nextString(), "payment.succeeded",
                payload, Instant.now().plusSeconds(10 * 60));
        assertEquals(401, sendCallback(future).getStatusCode().value());

        // invalid timestamp format with a correctly computed signature over that string
        String badTimestamp = "not-a-timestamp";
        String badTsSig = hmacHex(TEST_MOCK_SECRET, badTimestamp + "." + callbackId + "." + valid.rawBody());
        ResponseEntity<JsonNode> badTs = sendCallbackRawBody("mock", callbackId, badTimestamp,
                valid.rawBody().getBytes(StandardCharsets.UTF_8), badTsSig);
        assertEquals(401, badTs.getStatusCode().value());
        assertEquals("WEBHOOK_SIGNATURE_INVALID", badTs.getBody().path("code").asText());

        // unknown provider
        ResponseEntity<JsonNode> unknownProvider = sendCallback("alipay", valid);
        assertEquals(400, unknownProvider.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", unknownProvider.getBody().path("code").asText());

        // malformed JSON signed correctly
        String malformedRaw = "{broken";
        String malformedSig = hmacHex(TEST_MOCK_SECRET, timestamp + "." + callbackId + "." + malformedRaw);
        ResponseEntity<JsonNode> malformed = sendCallbackRawBody("mock", callbackId, timestamp,
                malformedRaw.getBytes(StandardCharsets.UTF_8), malformedSig);
        assertEquals(400, malformed.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", malformed.getBody().path("code").asText());

        // missing envelope fields
        String emptyBody = "{}";
        String emptySig = hmacHex(TEST_MOCK_SECRET, timestamp + "." + callbackId + "." + emptyBody);
        assertEquals(400, sendCallbackRawBody("mock", callbackId, timestamp,
                emptyBody.getBytes(StandardCharsets.UTF_8), emptySig).getStatusCode().value());

        // unknown event type (T12 refund not handled in T09)
        Map<String, Object> refundEnvelope = new LinkedHashMap<>();
        refundEnvelope.put("event_id", "refund-" + UuidV7.nextString());
        refundEnvelope.put("event_type", "refund.succeeded");
        refundEnvelope.put("occurred_at", Instant.now().toString());
        refundEnvelope.put("provider", "mock");
        refundEnvelope.put("payload", payload);
        SignedCallback refund = signEnvelope("refund-" + UuidV7.nextString(),
                Instant.now().getEpochSecond(), refundEnvelope);
        ResponseEntity<JsonNode> refundResponse = sendCallback(refund);
        assertEquals(400, refundResponse.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", refundResponse.getBody().path("code").asText());

        // provider body mismatch
        Map<String, Object> mismatchEnvelope = new LinkedHashMap<>();
        mismatchEnvelope.put("event_id", callbackId);
        mismatchEnvelope.put("event_type", "payment.succeeded");
        mismatchEnvelope.put("occurred_at", Instant.now().toString());
        mismatchEnvelope.put("provider", "other");
        mismatchEnvelope.put("payload", payload);
        SignedCallback mismatch = signEnvelope(callbackId, Instant.now().getEpochSecond(), mismatchEnvelope);
        assertEquals(400, sendCallback(mismatch).getStatusCode().value());

        // unknown order
        Map<String, Object> unknownOrderPayload = callbackPayload(s.order(), 1, s.order().payableCents());
        unknownOrderPayload.put("order_id", UuidV7.nextString());
        SignedCallback unknownOrder = signedCallback("cb-unknown-" + UuidV7.nextString(),
                "payment.succeeded", unknownOrderPayload, Instant.now());
        ResponseEntity<JsonNode> unknownOrderResponse = sendCallback(unknownOrder);
        assertEquals(400, unknownOrderResponse.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", unknownOrderResponse.getBody().path("code").asText());

        // nothing changed and nothing was consumed/recorded
        assertEquals("PENDING", paymentRow(s.order().orderId()).get("status"));
        assertEquals("PENDING_PAYMENT", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
        Map<String, Object> inv = jdbcTemplate.queryForMap(
                "SELECT on_hand, reserved FROM inventory WHERE sku_id = ?", s.product().skuId());
        assertEquals(10L, ((Number) inv.get("on_hand")).longValue());
        assertEquals(1L, ((Number) inv.get("reserved")).longValue());
        assertEquals(0, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ?", s.store()));
        assertEquals(0, count("SELECT COUNT(*) FROM processed_events"));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));
    }

    @Test
    void businessMismatchesRecordOneAnomalyAndLeaveStateUntouchedUntilValidCallback() {
        TestUser user = newUser("cb_mismatch");
        PaymentSetup s = setUpPayment(user, "Callback Mismatch", 2200, 1, 10);
        payOrder(user, s.order().orderId(), "cbmis-pay-key-1");
        Map<String, Object> payment = paymentRow(s.order().orderId());
        String paymentId = String.valueOf(payment.get("id"));
        String externalNo = String.valueOf(payment.get("external_payment_no"));

        Map<String, Object> wrongAmount = callbackPayload(s.order(), 1, s.order().payableCents() - 1);
        ResponseEntity<JsonNode> amountResponse = sendCallback(signedCallback(
                "cb-amt-" + UuidV7.nextString(), "payment.succeeded", wrongAmount, Instant.now()));
        assertEquals(200, amountResponse.getStatusCode().value());
        assertEquals("PAYMENT_EXCEPTION", amountResponse.getBody().path("data").path("outcome").asText());
        assertTrue(amountResponse.getBody().path("data").path("reason").asText().contains("AMOUNT_MISMATCH"));

        Map<String, Object> wrongAttempt = callbackPayload(s.order(), 2, s.order().payableCents());
        ResponseEntity<JsonNode> attemptResponse = sendCallback(signedCallback(
                "cb-attempt-" + UuidV7.nextString(), "payment.succeeded", wrongAttempt, Instant.now()));
        assertEquals("PAYMENT_EXCEPTION", attemptResponse.getBody().path("data").path("outcome").asText());
        assertTrue(attemptResponse.getBody().path("data").path("reason").asText().contains("STALE_ATTEMPT"));

        Map<String, Object> wrongPaymentId = callbackPayload(s.order(), 1, s.order().payableCents());
        wrongPaymentId.put("payment_id", UuidV7.nextString());
        ResponseEntity<JsonNode> paymentIdResponse = sendCallback(signedCallback(
                "cb-pid-" + UuidV7.nextString(), "payment.succeeded", wrongPaymentId, Instant.now()));
        assertEquals("PAYMENT_EXCEPTION", paymentIdResponse.getBody().path("data").path("outcome").asText());
        assertTrue(paymentIdResponse.getBody().path("data").path("reason").asText().contains("PAYMENT_ID_MISMATCH"));

        Map<String, Object> wrongExternal = callbackPayload(s.order(), 1, s.order().payableCents());
        wrongExternal.put("external_payment_no", "OTHER-NO");
        ResponseEntity<JsonNode> externalResponse = sendCallback(signedCallback(
                "cb-ext-" + UuidV7.nextString(), "payment.succeeded", wrongExternal, Instant.now()));
        assertEquals("PAYMENT_EXCEPTION", externalResponse.getBody().path("data").path("outcome").asText());
        assertTrue(externalResponse.getBody().path("data").path("reason").asText()
                .contains("EXTERNAL_PAYMENT_NO_MISMATCH"));

        assertEquals("PENDING", paymentRow(s.order().orderId()).get("status"));
        assertEquals("PENDING_PAYMENT", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
        Map<String, Object> inv = jdbcTemplate.queryForMap(
                "SELECT on_hand, reserved FROM inventory WHERE sku_id = ?", s.product().skuId());
        assertEquals(10L, ((Number) inv.get("on_hand")).longValue());
        assertEquals(1L, ((Number) inv.get("reserved")).longValue());

        Map<String, Object> anomaly = jdbcTemplate.queryForMap(
                "SELECT anomaly_type, risk_level, priority, status, active_key, evidence_json "
                        + "FROM anomaly_tickets WHERE store_id = ? AND order_id = ?",
                s.store(), s.order().orderId());
        assertEquals("PAYMENT_EXCEPTION", anomaly.get("anomaly_type"));
        assertEquals("HIGH", anomaly.get("risk_level"));
        assertEquals("P1", anomaly.get("priority"));
        assertEquals("OPEN", anomaly.get("status"));
        assertEquals("PAYMENT_EXCEPTION:ORDER:" + s.order().orderId(), anomaly.get("active_key"));
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? AND order_id = ?",
                s.store(), s.order().orderId()));
        String evidence = String.valueOf(anomaly.get("evidence_json"));
        assertFalse(evidence.contains("test-mock-payment-secret"));
        assertFalse(evidence.contains("X-Callback-Signature"));
        assertTrue(evidence.contains("amount") || evidence.contains("AMOUNT_MISMATCH"));

        Map<String, Object> correct = callbackPayload(s.order(), 1, s.order().payableCents());
        correct.put("payment_id", paymentId);
        correct.put("external_payment_no", externalNo);
        ResponseEntity<JsonNode> ok = sendCallback(signedCallback("cb-ok-" + UuidV7.nextString(),
                "payment.succeeded", correct, Instant.now()));
        assertEquals(200, ok.getStatusCode().value(), String.valueOf(ok.getBody()));
        assertEquals("PROCESSED", ok.getBody().path("data").path("outcome").asText());
        assertEquals("SUCCEEDED", paymentRow(s.order().orderId()).get("status"));
        assertEquals("PAID", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));
    }

    @Test
    void callbackIdDuplicateAndCrossPaymentReuseDoNotAffectOtherPayment() {
        TestUser userA = newUser("cb_cross_a");
        TestUser userB = newUser("cb_cross_b");
        PaymentSetup a = setUpPayment(userA, "Callback Cross A", 1500, 1, 10);
        PaymentSetup b = setUpPayment(userB, "Callback Cross B", 1700, 1, 10);
        payOrder(userA, a.order().orderId(), "cross-pay-a-1");
        payOrder(userB, b.order().orderId(), "cross-pay-b-1");
        String paymentA = String.valueOf(paymentRow(a.order().orderId()).get("id"));
        String paymentB = String.valueOf(paymentRow(b.order().orderId()).get("id"));
        String sharedCallbackId = "cb-shared-" + UuidV7.nextString();

        SignedCallback callbackA = signedCallback(sharedCallbackId, "payment.succeeded",
                callbackPayload(a.order(), 1, a.order().payableCents()), Instant.now());
        ResponseEntity<JsonNode> responseA = sendCallback(callbackA);
        assertEquals("PROCESSED", responseA.getBody().path("data").path("outcome").asText());
        ResponseEntity<JsonNode> duplicateA = sendCallback(callbackA);
        assertEquals(200, duplicateA.getStatusCode().value());
        assertEquals("DUPLICATE", duplicateA.getBody().path("data").path("outcome").asText());
        assertTrue(duplicateA.getBody().path("data").path("duplicate").asBoolean());
        assertEquals("PAID", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, a.order().orderId()));

        SignedCallback callbackB = signedCallback(sharedCallbackId, "payment.succeeded",
                callbackPayload(b.order(), 1, b.order().payableCents()), Instant.now());
        ResponseEntity<JsonNode> responseB = sendCallback(callbackB);
        assertEquals(200, responseB.getStatusCode().value(), String.valueOf(responseB.getBody()));
        JsonNode ackB = responseB.getBody().path("data");
        assertEquals("PAYMENT_EXCEPTION", ackB.path("outcome").asText());
        assertTrue(ackB.path("reason").asText().contains("CALLBACK_ID_REUSED"));
        assertEquals("PENDING_PAYMENT", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, b.order().orderId()));
        assertEquals("PENDING", paymentRow(b.order().orderId()).get("status"));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", b.store(), b.order().orderId()));
        assertEquals("PAID", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, a.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? AND order_id = ?",
                b.store(), b.order().orderId()));
        assertEquals(paymentA, String.valueOf(paymentRow(a.order().orderId()).get("id")));
        assertEquals(paymentB, String.valueOf(paymentRow(b.order().orderId()).get("id")));
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ? "
                        + "AND consumer_name = ?",
                com.shopops.payment.service.PaymentCallbackService.callbackEventId("mock", sharedCallbackId),
                "payment-callback:" + paymentA));
    }

    @Test
    void failureAfterSuccessAndFailureAfterFailureAreExplicitExceptions() {
        TestUser user = newUser("cb_fail_rules");
        PaymentSetup s = setUpPayment(user, "Callback Failure Rules", 1300, 1, 10);
        payOrder(user, s.order().orderId(), "failrules-pay-1");
        SignedCallback success = signedCallback("cb-fr-success-" + UuidV7.nextString(), "payment.succeeded",
                callbackPayload(s.order(), 1, s.order().payableCents()), Instant.now());
        assertEquals("PROCESSED", sendCallback(success).getBody().path("data").path("outcome").asText());
        SignedCallback failure = signedCallback("cb-fr-fail-" + UuidV7.nextString(), "payment.failed",
                callbackPayload(s.order(), 1, s.order().payableCents()), Instant.now());
        ResponseEntity<JsonNode> failureAfterSuccess = sendCallback(failure);
        assertEquals(200, failureAfterSuccess.getStatusCode().value());
        assertEquals("PAYMENT_EXCEPTION", failureAfterSuccess.getBody().path("data").path("outcome").asText());
        assertTrue(failureAfterSuccess.getBody().path("data").path("reason").asText()
                .contains("FAILURE_AFTER_SUCCESS"));
        assertEquals("SUCCEEDED", paymentRow(s.order().orderId()).get("status"));
        assertEquals("PAID", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));

        TestUser user2 = newUser("cb_fail_twice");
        PaymentSetup s2 = setUpPayment(user2, "Callback Failure Twice", 1400, 1, 10);
        payOrder(user2, s2.order().orderId(), "failtwice-pay-1");
        SignedCallback fail1 = signedCallback("cb-ft-1-" + UuidV7.nextString(), "payment.failed",
                callbackPayload(s2.order(), 1, s2.order().payableCents()), Instant.now());
        assertEquals("PROCESSED", sendCallback(fail1).getBody().path("data").path("outcome").asText());
        assertEquals("FAILED", paymentRow(s2.order().orderId()).get("status"));
        SignedCallback fail2 = signedCallback("cb-ft-2-" + UuidV7.nextString(), "payment.failed",
                callbackPayload(s2.order(), 1, s2.order().payableCents()), Instant.now());
        assertEquals("PAYMENT_EXCEPTION", sendCallback(fail2).getBody().path("data").path("outcome").asText());
        assertEquals("FAILED", paymentRow(s2.order().orderId()).get("status"));
        assertEquals("PENDING_PAYMENT", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s2.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? AND order_id = ?",
                s2.store(), s2.order().orderId()));
        assertNotNull(paymentRow(s2.order().orderId()).get("callback_id"));
    }
}
