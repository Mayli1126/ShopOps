package com.shopops.logistics.service;

import com.shopops.common.trace.TraceContextScope;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Component
@ConditionalOnProperty(prefix = "shopops.logistics", name = "stall-scan-enabled",
        havingValue = "true", matchIfMissing = true)
public class LogisticsStallScheduler {
    private final LogisticsStallService stallService;

    public LogisticsStallScheduler(LogisticsStallService stallService) {
        this.stallService = stallService;
    }

    @Scheduled(fixedDelayString = "${shopops.logistics.stall-scan-interval-ms:60000}")
    public void scan() {
        try (TraceContextScope ignored = TraceContextScope.ensure("sched-logistics-stall")) {
            stallService.scanStalledLogistics(LocalDateTime.now(ZoneOffset.UTC));
        }
    }
}
