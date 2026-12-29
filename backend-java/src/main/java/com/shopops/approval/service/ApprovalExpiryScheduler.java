package com.shopops.approval.service;

import com.shopops.common.trace.TraceContextScope;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Component
@ConditionalOnProperty(prefix = "shopops.approval", name = "expiry-scan-enabled",
        havingValue = "true", matchIfMissing = true)
public class ApprovalExpiryScheduler {
    private final ApprovalExpiryService expiryService;

    public ApprovalExpiryScheduler(ApprovalExpiryService expiryService) {
        this.expiryService = expiryService;
    }

    @Scheduled(fixedDelayString = "${shopops.approval.expiry-scan-interval-ms:60000}")
    public void scan() {
        try (TraceContextScope ignored = TraceContextScope.ensure("sched-approval-expiry")) {
            expiryService.scanExpiredApprovals(LocalDateTime.now(ZoneOffset.UTC));
        }
    }
}
