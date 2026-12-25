package com.shopops.order.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Component
@ConditionalOnProperty(prefix = "shopops.order", name = "timeout-scan-enabled",
        havingValue = "true", matchIfMissing = true)
public class OrderTimeoutScheduler {
    private final OrderTimeoutService timeoutService;

    public OrderTimeoutScheduler(OrderTimeoutService timeoutService) {
        this.timeoutService = timeoutService;
    }

    @Scheduled(fixedDelayString = "${shopops.order.timeout-scan-interval-ms:60000}")
    public void scan() {
        timeoutService.scanExpiredOrders(LocalDateTime.now(ZoneOffset.UTC));
    }
}
