package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.PaymentTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MallPaymentIT extends PaymentTestBase {

    @Test
    void m05SuccessCallbackConfirmsPaymentOrderAndInventoryAndDuplicateIsIdempotent() {
        TestUser user = newUser("pay_ok");
        Setup s = setup(user, "Pay Success", 3000, 2, 10);
        assertEquals(7000L, s.order().payableCents());

        ResponseEntity<JsonNode> pay = payOrder(user, s.order().orderId(), "pay-key-success-1");
        assertEquals(200, pay.getStatusCode().value(), String.valueOf(pay.getBody()));
        JsonNode payment = pay.getBody().path("data");
        String paymentId = payment.path("id").asText();
        assertEquals(s.order().orderId(), payment.path("order_id").asText());
        assertEquals(s.store(), payment.path("store_id").asText());
        assertEquals(user.id(), payment.path("user_id").asText());
        assertEquals(7000L, payment.path("amount_cents").asLong());
        assertEquals(1, payment.path("attempt_no").asInt());
        assertEquals("PENDING", payment.path("status").asText());
        assertEquals("MOCK", payment.path("channel").asText());
        assertTrue(payment.path("external_payment_no").asText().startsWith("MOCKPAY-"));
        assertTrue(payment.path("callback_id").isNull());
        assertTrue(payment.path("paid_at").isNull());
        assertFalse(payment.path("created_at").asText().isBlank());
        assertFalse(payment.path("updated_at").asText().isBlank());
        assertTrue(payment.path("mock_payment").path("available").asBoolean());
        assertEquals("mock", payment.path("mock_payment").path("provider").asText());
        assertEquals(2, payment.path("mock_payment").path("outcomes").size());

        JsonNode detail = getOrder(user, s.order().orderId()).getBody().path("data");
        assertEquals(1, detail.path("payments").size());
        assertEquals("PENDING", detail.path("payments").get(0).path("status").asText());
        assertEquals("PENDING", detail.path("latest_payment").path("status").asText());
        JsonNode summary = listOrders(user).getBody().path("data").path("items").get(0);
        assertFalse(summary.has("payments"));
        assertEquals("PENDING", summary.path("latest_payment").path("status").asText());

        String callbackId = "cb-success-" + UuidV7.nextString();
        Map<String, Object> payload = callbackPayload(s.order(), 1, 7000);
        payload.put("payment_id", paymentId);
        payload.put("external_payment_no", payment.path("external_payment_no").asText());
        SignedCallback callback = signedCallback(callbackId, "payment.succeeded", payload, Instant.now());
        ResponseEntity<JsonNode> callbackResponse = sendCallback(callback);
        assertEquals(200, callbackResponse.getStatusCode().value(), String.valueOf(callbackResponse.getBody()));
        JsonNode ack = callbackResponse.getBody().path("data");
        assertTrue(ack.path("received").asBoolean());
        assertFalse(ack.path("duplicate").asBoolean());
        assertEquals("PROCESSED", ack.path("outcome").asText());
        assertEquals(callbackId, ack.path("callback_id").asText());
        assertEquals(s.order().orderId(), ack.path("order_id").asText());
        assertEquals(paymentId, ack.path("payment_id").asText());
        assertEquals(1, ack.path("attempt_no").asInt());
        assertEquals("SUCCEEDED", ack.path("payment_status").asText());
        assertEquals("PAID", ack.path("order_status").asText());
        assertTrue(ack.path("reason").isNull());

        Map<String, Object> paymentRow = paymentRow(s.order().orderId());
        assertEquals("SUCCEEDED", paymentRow.get("status"));
        assertEquals(callbackId, paymentRow.get("callback_id"));
        assertNotNull(paymentRow.get("paid_at"));
        assertEquals(1L, ((Number) paymentRow.get("version")).longValue());
        Map<String, Object> orderRow = jdbcTemplate.queryForMap(
                "SELECT status, paid_at FROM orders WHERE id = ?", s.order().orderId());
        assertEquals("PAID", orderRow.get("status"));
        assertNotNull(orderRow.get("paid_at"));

        Map<String, Object> inv = jdbcTemplate.queryForMap(
                "SELECT on_hand, reserved, locked FROM inventory WHERE sku_id = ?", s.product().skuId());
        assertEquals(8L, ((Number) inv.get("on_hand")).longValue());
        assertEquals(0L, ((Number) inv.get("reserved")).longValue());
        assertEquals(0L, ((Number) inv.get("locked")).longValue());
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE' AND delta_on_hand = -2 AND delta_reserved = -2",
                s.store(), s.order().orderId()));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_RELEASE'", s.store(), s.order().orderId()));

        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? AND event_type = 'order.paid' "
                + "AND aggregate_id = ?", s.store(), s.order().orderId()));
        Map<String, Object> paidPayload = jdbcTemplate.queryForMap(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.order_id')) AS order_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.user_id')) AS user_id, "
                        + "JSON_EXTRACT(payload_json, '$.payable_cents') AS payable_cents, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.paid_at')) AS paid_at "
                        + "FROM outbox_events WHERE store_id = ? AND event_type = 'order.paid' AND aggregate_id = ?",
                s.store(), s.order().orderId());
        assertEquals(s.order().orderId(), paidPayload.get("order_id"));
        assertEquals(user.id(), paidPayload.get("user_id"));
        assertEquals(7000L, Long.parseLong(String.valueOf(paidPayload.get("payable_cents"))));
        String paidAt = String.valueOf(paidPayload.get("paid_at"));
        assertTrue(paidAt.endsWith("Z"));
        Instant.parse(paidAt);

        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'payment.callback.processed' AND aggregate_id = ?", s.store(), paymentId));
        Map<String, Object> callbackPayload = jdbcTemplate.queryForMap(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.payment_id')) AS payment_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.order_id')) AS order_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.callback_id')) AS callback_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.status')) AS status "
                        + "FROM outbox_events WHERE store_id = ? AND event_type = 'payment.callback.processed' "
                        + "AND aggregate_id = ?", s.store(), paymentId);
        assertEquals(paymentId, callbackPayload.get("payment_id"));
        assertEquals(s.order().orderId(), callbackPayload.get("order_id"));
        assertEquals(callbackId, callbackPayload.get("callback_id"));
        assertEquals("SUCCEEDED", callbackPayload.get("status"));

        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? AND action = 'PAYMENT_SUCCEEDED' "
                + "AND biz_id = ?", s.store(), paymentId));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? AND action = 'ORDER_PAID' "
                + "AND biz_id = ?", s.store(), s.order().orderId()));
        String auditText = String.valueOf(jdbcTemplate.queryForObject(
                "SELECT after_json FROM audit_logs WHERE store_id = ? AND action = 'PAYMENT_SUCCEEDED'",
                String.class, s.store()));
        assertFalse(auditText.contains(payment.path("external_payment_no").asText()));

        JsonNode detailAfter = getOrder(user, s.order().orderId()).getBody().path("data");
        assertEquals("PAID", detailAfter.path("status").asText());
        assertEquals("SUCCEEDED", detailAfter.path("payments").get(0).path("status").asText());
        assertEquals("SUCCEEDED", detailAfter.path("latest_payment").path("status").asText());
        JsonNode summaryAfter = listOrders(user).getBody().path("data").path("items").get(0);
        assertEquals("PAID", summaryAfter.path("status").asText());
        assertEquals("SUCCEEDED", summaryAfter.path("latest_payment").path("status").asText());

        // exact duplicate delivery: one effect set only
        ResponseEntity<JsonNode> duplicate = sendCallback(callback);
        assertEquals(200, duplicate.getStatusCode().value(), String.valueOf(duplicate.getBody()));
        JsonNode duplicateAck = duplicate.getBody().path("data");
        assertTrue(duplicateAck.path("duplicate").asBoolean());
        assertEquals("DUPLICATE", duplicateAck.path("outcome").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? AND event_type = 'order.paid' "
                + "AND aggregate_id = ?", s.store(), s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?",
                com.shopops.payment.service.PaymentCallbackService.callbackEventId("mock", callbackId)));
    }

    @Test
    void m05FailureRetryAndOldAttemptCallbackCannotPayCurrentOrder() {
        TestUser user = newUser("pay_retry");
        Setup s = setup(user, "Pay Retry", 2500, 1, 10);
        JsonNode firstPay = payOrder(user, s.order().orderId(), "pay-retry-key-1").getBody().path("data");
        String paymentId = firstPay.path("id").asText();
        String firstExternalNo = firstPay.path("external_payment_no").asText();

        String failCallbackId = "cb-fail-" + UuidV7.nextString();
        SignedCallback failed = signedCallback(failCallbackId, "payment.failed",
                callbackPayload(s.order(), 1, s.order().payableCents()), Instant.now());
        ResponseEntity<JsonNode> failResponse = sendCallback(failed);
        assertEquals(200, failResponse.getStatusCode().value(), String.valueOf(failResponse.getBody()));
        JsonNode failAck = failResponse.getBody().path("data");
        assertEquals("PROCESSED", failAck.path("outcome").asText());
        assertEquals("FAILED", failAck.path("payment_status").asText());
        assertEquals("PENDING_PAYMENT", failAck.path("order_status").asText());

        Map<String, Object> paymentRow = paymentRow(s.order().orderId());
        assertEquals("FAILED", paymentRow.get("status"));
        assertEquals(failCallbackId, paymentRow.get("callback_id"));
        assertNull(paymentRow.get("paid_at"));
        assertEquals("PENDING_PAYMENT", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
        Map<String, Object> inv = jdbcTemplate.queryForMap(
                "SELECT on_hand, reserved FROM inventory WHERE sku_id = ?", s.product().skuId());
        assertEquals(10L, ((Number) inv.get("on_hand")).longValue());
        assertEquals(1L, ((Number) inv.get("reserved")).longValue());
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type IN ('ORDER_CONFIRM_SALE','ORDER_RELEASE')", s.store(), s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'payment.callback.processed' AND aggregate_id = ? "
                + "AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.status')) = 'FAILED'", s.store(), paymentId));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? AND event_type = 'order.paid' "
                + "AND aggregate_id = ?", s.store(), s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? AND action = 'PAYMENT_FAILED' "
                + "AND biz_id = ?", s.store(), paymentId));

        ResponseEntity<JsonNode> retry = payOrder(user, s.order().orderId(), "pay-retry-key-2");
        assertEquals(200, retry.getStatusCode().value(), String.valueOf(retry.getBody()));
        JsonNode retryPayment = retry.getBody().path("data");
        assertEquals(paymentId, retryPayment.path("id").asText());
        assertEquals(2, retryPayment.path("attempt_no").asInt());
        assertEquals("PENDING", retryPayment.path("status").asText());
        assertTrue(retryPayment.path("callback_id").isNull());
        assertTrue(retryPayment.path("paid_at").isNull());
        assertNotEquals(firstExternalNo, retryPayment.path("external_payment_no").asText());
        assertEquals(s.order().payableCents(), retryPayment.path("amount_cents").asLong());

        String staleCallbackId = "cb-stale-" + UuidV7.nextString();
        SignedCallback stale = signedCallback(staleCallbackId, "payment.succeeded",
                callbackPayload(s.order(), 1, s.order().payableCents()), Instant.now());
        ResponseEntity<JsonNode> staleResponse = sendCallback(stale);
        assertEquals(200, staleResponse.getStatusCode().value(), String.valueOf(staleResponse.getBody()));
        JsonNode staleAck = staleResponse.getBody().path("data");
        assertEquals("PAYMENT_EXCEPTION", staleAck.path("outcome").asText());
        assertTrue(staleAck.path("reason").asText().contains("STALE_ATTEMPT"));

        Map<String, Object> afterStale = paymentRow(s.order().orderId());
        assertEquals("PENDING", afterStale.get("status"));
        assertEquals(2, ((Number) afterStale.get("attempt_no")).intValue());
        assertEquals("PENDING_PAYMENT", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? AND order_id = ? "
                + "AND anomaly_type = 'PAYMENT_EXCEPTION' AND status = 'OPEN' AND risk_level = 'HIGH' "
                + "AND priority = 'P1' AND active_key = ?", s.store(), s.order().orderId(),
                "PAYMENT_EXCEPTION:ORDER:" + s.order().orderId()));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));

        String successCallbackId = "cb-attempt2-" + UuidV7.nextString();
        SignedCallback success = signedCallback(successCallbackId, "payment.succeeded",
                callbackPayload(s.order(), 2, s.order().payableCents()), Instant.now());
        ResponseEntity<JsonNode> successResponse = sendCallback(success);
        assertEquals(200, successResponse.getStatusCode().value(), String.valueOf(successResponse.getBody()));
        assertEquals("PROCESSED", successResponse.getBody().path("data").path("outcome").asText());
        assertEquals("PAID", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
        Map<String, Object> finalPayment = paymentRow(s.order().orderId());
        assertEquals("SUCCEEDED", finalPayment.get("status"));
        assertEquals(2, ((Number) finalPayment.get("attempt_no")).intValue());
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));
    }

    @Test
    void m05TimeoutAndLateSuccessCannotRecoverOrder() {
        TestUser user = newUser("pay_timeout");
        Setup s = setup(user, "Pay Timeout", 2000, 1, 10);
        JsonNode pay = payOrder(user, s.order().orderId(), "pay-timeout-key-1").getBody().path("data");
        String paymentId = pay.path("id").asText();
        setOrderDeadlinePast(s.order().orderId());
        int cancelled = orderTimeoutService.scanExpiredOrders(LocalDateTime.now(ZoneOffset.UTC));
        assertEquals(1, cancelled);
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
        Map<String, Object> paymentRow = paymentRow(s.order().orderId());
        assertEquals("TIMEOUT", paymentRow.get("status"));
        assertNull(paymentRow.get("paid_at"));
        Map<String, Object> inv = jdbcTemplate.queryForMap(
                "SELECT on_hand, reserved FROM inventory WHERE sku_id = ?", s.product().skuId());
        assertEquals(10L, ((Number) inv.get("on_hand")).longValue());
        assertEquals(0L, ((Number) inv.get("reserved")).longValue());
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_RELEASE'", s.store(), s.order().orderId()));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? AND action = 'PAYMENT_TIMEOUT' "
                + "AND biz_id = ?", s.store(), paymentId));

        // late success after timeout: anomaly, no resurrection
        String lateCallbackId = "cb-late-" + UuidV7.nextString();
        SignedCallback late = signedCallback(lateCallbackId, "payment.succeeded",
                callbackPayload(s.order(), 1, s.order().payableCents()), Instant.now());
        ResponseEntity<JsonNode> lateResponse = sendCallback(late);
        assertEquals(200, lateResponse.getStatusCode().value(), String.valueOf(lateResponse.getBody()));
        JsonNode lateAck = lateResponse.getBody().path("data");
        assertEquals("PAYMENT_EXCEPTION", lateAck.path("outcome").asText());
        assertEquals("CANCELLED", lateAck.path("order_status").asText());
        assertEquals("TIMEOUT", lateAck.path("payment_status").asText());
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
        assertEquals("TIMEOUT", paymentRow(s.order().orderId()).get("status"));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? AND order_id = ? "
                + "AND anomaly_type = 'PAYMENT_EXCEPTION'", s.store(), s.order().orderId()));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? AND event_type = 'order.paid' "
                + "AND aggregate_id = ?", s.store(), s.order().orderId()));
        // same late callback id idempotent
        ResponseEntity<JsonNode> lateDup = sendCallback(late);
        assertEquals("DUPLICATE", lateDup.getBody().path("data").path("outcome").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? AND order_id = ? "
                + "AND anomaly_type = 'PAYMENT_EXCEPTION'", s.store(), s.order().orderId()));

        // deadline passed but scanner not run yet: success callback records exception, does not pay
        TestUser user2 = newUser("pay_late");
        Setup s2 = setup(user2, "Pay Late", 1500, 1, 10);
        JsonNode pay2 = payOrder(user2, s2.order().orderId(), "pay-late-key-1").getBody().path("data");
        setOrderDeadlinePast(s2.order().orderId());
        String afterDeadlineId = "cb-after-deadline-" + UuidV7.nextString();
        SignedCallback afterDeadline = signedCallback(afterDeadlineId, "payment.succeeded",
                callbackPayload(s2.order(), 1, s2.order().payableCents()), Instant.now());
        ResponseEntity<JsonNode> afterDeadlineResponse = sendCallback(afterDeadline);
        assertEquals(200, afterDeadlineResponse.getStatusCode().value());
        JsonNode afterDeadlineAck = afterDeadlineResponse.getBody().path("data");
        assertEquals("PAYMENT_EXCEPTION", afterDeadlineAck.path("outcome").asText());
        assertTrue(afterDeadlineAck.path("reason").asText().contains("LATE_CALLBACK_AFTER_TIMEOUT"));
        assertEquals("PENDING_PAYMENT", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s2.order().orderId()));
        assertEquals("PENDING", paymentRow(s2.order().orderId()).get("status"));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", s2.store(), s2.order().orderId()));
        assertEquals(1, orderTimeoutService.scanExpiredOrders(LocalDateTime.now(ZoneOffset.UTC)));
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s2.order().orderId()));
        assertEquals("TIMEOUT", paymentRow(s2.order().orderId()).get("status"));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_RELEASE'", s2.store(), s2.order().orderId()));
        assertNotNull(pay2.path("id").asText());
    }

    @Test
    void m05DifferentCallbackIdDuplicateSuccessRecordsExceptionWithoutDoubleEffect() {
        TestUser user = newUser("pay_dup_success");
        Setup s = setup(user, "Pay Duplicate Success", 1800, 1, 10);
        payOrder(user, s.order().orderId(), "pay-dups-key-1");
        SignedCallback first = signedCallback("cb-dup-1-" + UuidV7.nextString(), "payment.succeeded",
                callbackPayload(s.order(), 1, s.order().payableCents()), Instant.now());
        assertEquals("PROCESSED", sendCallback(first).getBody().path("data").path("outcome").asText());
        SignedCallback second = signedCallback("cb-dup-2-" + UuidV7.nextString(), "payment.succeeded",
                callbackPayload(s.order(), 1, s.order().payableCents()), Instant.now());
        ResponseEntity<JsonNode> secondResponse = sendCallback(second);
        assertEquals(200, secondResponse.getStatusCode().value());
        assertEquals("PAYMENT_EXCEPTION", secondResponse.getBody().path("data").path("outcome").asText());
        assertTrue(secondResponse.getBody().path("data").path("reason").asText()
                .contains("DUPLICATE_SUCCESS_CALLBACK"));
        SignedCallback third = signedCallback("cb-dup-3-" + UuidV7.nextString(), "payment.succeeded",
                callbackPayload(s.order(), 1, s.order().payableCents()), Instant.now());
        assertEquals("PAYMENT_EXCEPTION", sendCallback(third).getBody().path("data").path("outcome").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? AND order_id = ? "
                + "AND anomaly_type = 'PAYMENT_EXCEPTION'", s.store(), s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? AND biz_id = ? "
                + "AND change_type = 'ORDER_CONFIRM_SALE'", s.store(), s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? AND event_type = 'order.paid' "
                + "AND aggregate_id = ?", s.store(), s.order().orderId()));
        assertEquals("PAID", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
    }

    @Test
    void payIdempotencyChannelAndStateErrors() {
        TestUser user = newUser("pay_errors");
        TestUser other = newUser("pay_other");
        Setup s = setup(user, "Pay Errors", 1200, 1, 10);
        JsonNode beforePayDetail = getOrder(user, s.order().orderId()).getBody().path("data");
        assertTrue(beforePayDetail.path("latest_payment").isNull());
        assertTrue(beforePayDetail.path("payments").isArray());
        assertEquals(0, beforePayDetail.path("payments").size());
        JsonNode beforePaySummary = listOrders(user).getBody().path("data").path("items").get(0);
        assertTrue(beforePaySummary.path("latest_payment").isNull());
        assertFalse(beforePaySummary.has("payments"));
        ResponseEntity<JsonNode> first = payOrder(user, s.order().orderId(), "pay-err-key-0001");
        assertEquals(200, first.getStatusCode().value(), String.valueOf(first.getBody()));
        String paymentId = first.getBody().path("data").path("id").asText();
        ResponseEntity<JsonNode> replay = payOrder(user, s.order().orderId(), "pay-err-key-0001");
        assertEquals(200, replay.getStatusCode().value());
        assertEquals(paymentId, replay.getBody().path("data").path("id").asText());
        assertEquals(1, replay.getBody().path("data").path("attempt_no").asInt());
        ResponseEntity<JsonNode> newKeyPending = payOrder(user, s.order().orderId(), "pay-err-key-0002");
        assertEquals(200, newKeyPending.getStatusCode().value());
        assertEquals(paymentId, newKeyPending.getBody().path("data").path("id").asText());
        assertEquals(1, newKeyPending.getBody().path("data").path("attempt_no").asInt());
        assertEquals(1, count("SELECT COUNT(*) FROM payments WHERE order_id = ?", s.order().orderId()));

        ResponseEntity<JsonNode> badChannel = payOrder(user, s.order().orderId(), "pay-err-key-0003",
                TestHttpSupport.map("channel", "ALIPAY"));
        assertEquals(400, badChannel.getStatusCode().value());
        assertEquals("VALIDATION_ERROR", badChannel.getBody().path("code").asText());
        assertEquals("channel", badChannel.getBody().path("details").path("field").asText());
        ResponseEntity<JsonNode> badKey = payOrder(user, s.order().orderId(), "short");
        assertEquals(400, badKey.getStatusCode().value());
        ResponseEntity<JsonNode> otherUser = payOrder(other, s.order().orderId(), "pay-err-key-0004");
        assertEquals(404, otherUser.getStatusCode().value());
        assertEquals("NOT_FOUND", otherUser.getBody().path("code").asText());
        ResponseEntity<JsonNode> missing = payOrder(user, UuidV7.nextString(), "pay-err-key-0005");
        assertEquals(404, missing.getStatusCode().value());

        // expired order rejected before creating payment
        TestUser expiredUser = newUser("pay_expired");
        Setup expired = setup(expiredUser, "Pay Expired", 1000, 1, 10);
        setOrderDeadlinePast(expired.order().orderId());
        ResponseEntity<JsonNode> timeout = payOrder(expiredUser, expired.order().orderId(), "pay-exp-key-0001");
        assertEquals(409, timeout.getStatusCode().value());
        assertEquals("PAYMENT_TIMEOUT", timeout.getBody().path("code").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM payments WHERE order_id = ?", expired.order().orderId()));

        // cancelled order cannot pay
        String cancelKey = "cancel-err-key-0001";
        ResponseEntity<JsonNode> cancelled = TestHttpSupport.post(restTemplate,
                url("/api/mall/orders/" + s.order().orderId() + "/cancel"),
                TestHttpSupport.map("reason", "不要了"),
                headersWithKey(user, cancelKey));
        assertEquals(200, cancelled.getStatusCode().value(), String.valueOf(cancelled.getBody()));
        ResponseEntity<JsonNode> afterCancel = payOrder(user, s.order().orderId(), "pay-err-key-0006");
        assertEquals(409, afterCancel.getStatusCode().value());
        assertEquals("ORDER_NOT_PAYABLE", afterCancel.getBody().path("code").asText());

        // paid order cannot pay again
        TestUser paidUser = newUser("pay_paid_again");
        Setup paid = setup(paidUser, "Pay Paid Again", 1100, 1, 10);
        payOrder(paidUser, paid.order().orderId(), "pay-paid-key-0001");
        SignedCallback success = signedCallback("cb-paid-again-" + UuidV7.nextString(), "payment.succeeded",
                callbackPayload(paid.order(), 1, paid.order().payableCents()), Instant.now());
        assertEquals("PROCESSED", sendCallback(success).getBody().path("data").path("outcome").asText());
        ResponseEntity<JsonNode> afterPaid = payOrder(paidUser, paid.order().orderId(), "pay-paid-key-0002");
        assertEquals(409, afterPaid.getStatusCode().value());
        assertEquals("ORDER_NOT_PAYABLE", afterPaid.getBody().path("code").asText());
    }

    private org.springframework.http.HttpHeaders headersWithKey(TestUser user, String key) {
        org.springframework.http.HttpHeaders headers = TestHttpSupport.headers(
                TestHttpSupport.uniqueIp(), user.token(), null, null);
        headers.set("Idempotency-Key", key);
        return headers;
    }

    private ResponseEntity<JsonNode> getOrder(TestUser user, String orderId) {
        return TestHttpSupport.get(restTemplate, url("/api/mall/orders/" + orderId),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
    }

    private ResponseEntity<JsonNode> listOrders(TestUser user) {
        return TestHttpSupport.get(restTemplate, url("/api/mall/orders"),
                TestHttpSupport.headers(TestHttpSupport.uniqueIp(), user.token(), null, null));
    }

    private Setup setup(TestUser user, String prefix, long priceCents, int quantity, long onHand) {
        String store = newStore(prefix + " Store");
        String category = newCategory(prefix + " Category");
        setPaymentOrderConfig(store, 30, 1000, 9900, 5, 24);
        ProductSku product = newOnlineProduct(store, category, prefix + " Product", priceCents, onHand);
        OrderFixture order = createOrder(user, store, product, quantity);
        return new Setup(store, category, product, order);
    }

    private record Setup(String store, String category, ProductSku product, OrderFixture order) {
    }
}
