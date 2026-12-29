package com.shopops.payment.service;

import com.shopops.common.trace.TraceContextScope;
import com.shopops.payment.repository.PaymentRepository;
import com.shopops.payment.repository.PaymentRows.PaymentRow;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T09 minimal stuck-PENDING detection (payment_pending_stuck_hours, default 24h). Writes/updates
 * anomaly_tickets(PAYMENT_EXCEPTION, HIGH, P1) + audit only; no Outbox and no payment state change
 * (T14 owns full anomaly scanning/workflow).
 */
@Service
public class PaymentStuckService {
    private final PaymentRepository paymentRepository;
    private final PaymentConfigService paymentConfigService;
    private final PaymentAnomalyService anomalyService;
    private final TransactionTemplate transactionTemplate;
    private final int batchSize;

    public PaymentStuckService(PaymentRepository paymentRepository,
                               PaymentConfigService paymentConfigService,
                               PaymentAnomalyService anomalyService,
                               PlatformTransactionManager transactionManager,
                               @Value("${shopops.payment.stuck-scan-batch-size:200}") int batchSize) {
        this.paymentRepository = paymentRepository;
        this.paymentConfigService = paymentConfigService;
        this.anomalyService = anomalyService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.batchSize = Math.max(1, batchSize);
    }

    public int scanStuckPendingPayments(LocalDateTime now) {
        try (TraceContextScope ignored = TraceContextScope.ensure("sched-payment-stuck")) {
            List<PaymentRow> candidates = paymentRepository.findPendingCandidates(batchSize);
            Map<String, PaymentConfigService.PaymentConfig> configCache = new HashMap<>();
            int detected = 0;
            for (PaymentRow payment : candidates) {
                PaymentConfigService.PaymentConfig config = configCache.computeIfAbsent(
                        payment.storeId(), paymentConfigService::load);
                LocalDateTime threshold = payment.createdAt().plusHours(config.pendingStuckHours());
                if (!now.isAfter(threshold)) {
                    continue;
                }
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("payment_id", payment.id());
                evidence.put("order_id", payment.orderId());
                evidence.put("attempt_no", payment.attemptNo());
                evidence.put("status", payment.status());
                evidence.put("created_at", PaymentSupport.isoInstant(payment.createdAt()));
                evidence.put("payment_pending_stuck_hours", config.pendingStuckHours());
                transactionTemplate.executeWithoutResult(tx ->
                        anomalyService.recordPaymentException(payment.storeId(), payment.orderId(),
                                "PENDING_STUCK", evidence, "PAYMENT_STUCK_SCAN", now));
                detected++;
            }
            return detected;
        }
    }
}
