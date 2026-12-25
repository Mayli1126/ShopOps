package com.shopops.integration;

import com.shopops.support.PaymentTestBase;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaymentStuckIT extends PaymentTestBase {

    @Test
    void stuckPendingPaymentUsesDefault24hThresholdAndDeduplicatesAnomaly() {
        TestUser user = newUser("stuck_default");
        PaymentSetup s = setUpPayment(user, "Stuck Default", 1400, 1, 10);
        payOrder(user, s.order().orderId(), "stuck-pay-key-0001");
        setPaymentCreatedAtPast(s.order().orderId(), 25);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        assertEquals(1, paymentStuckService.scanStuckPendingPayments(now));
        Map<String, Object> anomaly = jdbcTemplate.queryForMap(
                "SELECT anomaly_type, risk_level, priority, status, active_key, evidence_json "
                        + "FROM anomaly_tickets WHERE store_id = ? AND order_id = ?",
                s.store(), s.order().orderId());
        assertEquals("PAYMENT_EXCEPTION", anomaly.get("anomaly_type"));
        assertEquals("HIGH", anomaly.get("risk_level"));
        assertEquals("P1", anomaly.get("priority"));
        assertEquals("OPEN", anomaly.get("status"));
        assertEquals("PAYMENT_EXCEPTION:ORDER:" + s.order().orderId(), anomaly.get("active_key"));
        String evidence = String.valueOf(anomaly.get("evidence_json"));
        assertTrue(evidence.contains("PENDING_STUCK"));
        assertEquals("PENDING", paymentRow(s.order().orderId()).get("status"));
        assertEquals("PENDING_PAYMENT", jdbcTemplate.queryForObject(
                "SELECT status FROM orders WHERE id = ?", String.class, s.order().orderId()));
        assertEquals(1, count("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'PAYMENT_EXCEPTION_RECORDED'", s.store()));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'anomaly.detected'", s.store()));

        assertEquals(1, paymentStuckService.scanStuckPendingPayments(now.plusHours(1)));
        assertEquals(1, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? AND order_id = ? "
                + "AND anomaly_type = 'PAYMENT_EXCEPTION'", s.store(), s.order().orderId()));
        assertTrue(count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ? AND order_id = ?",
                s.store(), s.order().orderId()) == 1);
    }

    @Test
    void stuckPendingPaymentUsesStoreThresholdAndIgnoresFreshPayments() {
        TestUser user = newUser("stuck_custom");
        String store = newStore("Stuck Custom Store");
        String category = newCategory("Stuck Custom Category");
        setPaymentOrderConfig(store, 30, 1000, 9900, 5, 1);
        ProductSku product = newOnlineProduct(store, category, "Stuck Custom Product", 1200, 10);
        OrderFixture order = createOrder(user, store, product, 1);
        payOrder(user, order.orderId(), "stuck-custom-pay-1");
        // fresh payment below custom 1h threshold is not flagged
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        assertEquals(0, paymentStuckService.scanStuckPendingPayments(now));
        assertEquals(0, count("SELECT COUNT(*) FROM anomaly_tickets WHERE store_id = ?", store));

        setPaymentCreatedAtPast(order.orderId(), 2);
        assertEquals(1, paymentStuckService.scanStuckPendingPayments(now));
        Map<String, Object> anomaly = jdbcTemplate.queryForMap(
                "SELECT evidence_json FROM anomaly_tickets WHERE store_id = ? AND order_id = ?",
                store, order.orderId());
        String evidence = String.valueOf(anomaly.get("evidence_json"));
        assertTrue(evidence.contains("PENDING_STUCK"));
        assertTrue(evidence.replace(" ", "").contains("\"payment_pending_stuck_hours\":1"));
        assertFalse(evidence.contains(TEST_MOCK_SECRET));
    }
}
