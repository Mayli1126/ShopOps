package com.shopops.approval.service;

import com.shopops.common.trace.TraceContextScope;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Component
@ConditionalOnProperty(prefix = "shopops.approval", name = "execution-scan-enabled",
        havingValue = "true", matchIfMissing = true)
public class ApprovalExecutionScheduler {
    private final ApprovalExecutionDispatcher dispatcher;

    public ApprovalExecutionScheduler(ApprovalExecutionDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @Scheduled(fixedDelayString = "${shopops.approval.execution-scan-interval-ms:5000}")
    public void scan() {
        try (TraceContextScope ignored = TraceContextScope.ensure("sched-approval-execution")) {
            dispatcher.scanDueExecutions(LocalDateTime.now(ZoneOffset.UTC));
        }
    }
}
