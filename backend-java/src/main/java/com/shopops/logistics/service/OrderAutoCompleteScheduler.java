package com.shopops.logistics.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Component
@ConditionalOnProperty(prefix = "shopops.logistics", name = "auto-complete-scan-enabled",
        havingValue = "true", matchIfMissing = true)
public class OrderAutoCompleteScheduler {
    private final OrderAutoCompleteService autoCompleteService;

    public OrderAutoCompleteScheduler(OrderAutoCompleteService autoCompleteService) {
        this.autoCompleteService = autoCompleteService;
    }

    @Scheduled(fixedDelayString = "${shopops.logistics.auto-complete-scan-interval-ms:60000}")
    public void scan() {
        autoCompleteService.scanAutoCompleteOrders(LocalDateTime.now(ZoneOffset.UTC));
    }
}
