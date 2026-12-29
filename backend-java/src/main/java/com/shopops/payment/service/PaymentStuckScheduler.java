package com.shopops.payment.service;

import com.shopops.common.trace.TraceContextScope;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Component
@ConditionalOnProperty(prefix = "shopops.payment", name = "stuck-scan-enabled",
        havingValue = "true", matchIfMissing = true)
public class PaymentStuckScheduler {
    private final PaymentStuckService stuckService;

    public PaymentStuckScheduler(PaymentStuckService stuckService) {
        this.stuckService = stuckService;
    }

    @Scheduled(fixedDelayString = "${shopops.payment.stuck-scan-interval-ms:60000}")
    public void scan() {
        try (TraceContextScope ignored = TraceContextScope.ensure("sched-payment-stuck")) {
            stuckService.scanStuckPendingPayments(LocalDateTime.now(ZoneOffset.UTC));
        }
    }
}
