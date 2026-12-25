package com.shopops.payment.service;

import com.shopops.common.audit.SecurityAuditService;
import com.shopops.payment.repository.PaymentRepository;
import com.shopops.payment.repository.PaymentRows.PaymentRow;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Payment status updates invoked from T08 order cancel/timeout transactions. Callers already hold
 * the order row lock (order -> payment lock order); no new transaction is started here.
 */
@Service
public class PaymentLifecycleService {
    private final PaymentRepository paymentRepository;
    private final SecurityAuditService securityAuditService;

    public PaymentLifecycleService(PaymentRepository paymentRepository,
                                   SecurityAuditService securityAuditService) {
        this.paymentRepository = paymentRepository;
        this.securityAuditService = securityAuditService;
    }

    public void cancelPendingPaymentOnOrderCancel(String storeId, String orderId, String userId,
                                                  LocalDateTime now) {
        PaymentRow before = paymentRepository.findByOrderIdForUpdate(orderId).orElse(null);
        if (before == null || !"PENDING".equals(before.status())) {
            return;
        }
        int updated = paymentRepository.markCancelledIfPending(orderId, now);
        if (updated != 1) {
            return;
        }
        PaymentRow after = paymentRepository.findByOrderId(orderId).orElse(before);
        securityAuditService.recordStore(storeId, "USER", userId, "MALL_API", "PAYMENT",
                before.id(), "PAYMENT_CANCELLED", statusView(before), statusView(after));
    }

    public void timeoutPendingPaymentOnOrderTimeout(String storeId, String orderId,
                                                    LocalDateTime now) {
        PaymentRow before = paymentRepository.findByOrderIdForUpdate(orderId).orElse(null);
        if (before == null || !"PENDING".equals(before.status())) {
            return;
        }
        int updated = paymentRepository.markTimeoutIfPending(orderId, now);
        if (updated != 1) {
            return;
        }
        PaymentRow after = paymentRepository.findByOrderId(orderId).orElse(before);
        securityAuditService.recordStore(storeId, "SYSTEM", null, "ORDER_TIMEOUT", "PAYMENT",
                before.id(), "PAYMENT_TIMEOUT", statusView(before), statusView(after));
    }

    private static Map<String, Object> statusView(PaymentRow row) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("payment_id", row.id());
        map.put("order_id", row.orderId());
        map.put("status", row.status());
        map.put("amount_cents", row.amountCents());
        map.put("attempt_no", row.attemptNo());
        return map;
    }
}
