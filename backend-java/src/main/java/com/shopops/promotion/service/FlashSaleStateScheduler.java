package com.shopops.promotion.service;

import com.shopops.common.trace.TraceContextScope;
import com.shopops.promotion.repository.FlashSaleRepository;
import com.shopops.promotion.repository.PromotionRows.FlashActivityRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.Set;

/** T18 scheduler: SCHEDULED->ACTIVE at start_at and auto-END at end_at (releasing unallocated stock). */
@Component
public class FlashSaleStateScheduler {
    private static final Logger log = LoggerFactory.getLogger(FlashSaleStateScheduler.class);

    private final FlashSaleRepository repository;
    private final FlashSaleService flashSaleService;
    private final boolean enabled;

    public FlashSaleStateScheduler(FlashSaleRepository repository,
                                   FlashSaleService flashSaleService,
                                   @Value("${shopops.flash-sale.state-enabled:true}") boolean enabled) {
        this.repository = repository;
        this.flashSaleService = flashSaleService;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${shopops.flash-sale.state-interval-ms:500}")
    public void scheduledSync() {
        if (!enabled) {
            return;
        }
        try (TraceContextScope ignored = TraceContextScope.ensure("sched-flash-state")) {
            try {
                LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
                Set<String> storeIds = new LinkedHashSet<>();
                for (FlashActivityRow row : repository.listAllDueOrActive(now)) {
                    storeIds.add(row.storeId());
                }
                for (String storeId : storeIds) {
                    flashSaleService.syncStore(storeId, now);
                }
            } catch (RuntimeException ex) {
                log.warn("Flash sale state scheduler failed: {}", ex.getClass().getSimpleName());
            }
        }
    }
}
