package com.shopops.logistics.service;

import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.trace.TraceContextScope;
import com.shopops.logistics.repository.LogisticsRepository;
import com.shopops.logistics.repository.LogisticsRows.LogisticsEventRow;
import com.shopops.logistics.repository.LogisticsRows.LogisticsRow;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Scans shipped, not-delivered ORIGINAL logistics whose latest effective event is older than
 * logistics_stall_hours (ANOMALY config fallback SeedCatalog), transitions to STALLED, emits
 * logistics.updated, and upserts LOGISTICS_STALLED anomaly (risk by generic duration thresholds).
 */
@Service
public class LogisticsStallService {
    private final LogisticsRepository logisticsRepository;
    private final OrderRepository orderRepository;
    private final LogisticsConfigService configService;
    private final LogisticsAnomalyService anomalyService;
    private final OutboxEventService outboxEventService;
    private final SecurityAuditService securityAuditService;
    private final TransactionTemplate transactionTemplate;
    private final int batchSize;

    public LogisticsStallService(LogisticsRepository logisticsRepository,
                                 OrderRepository orderRepository,
                                 LogisticsConfigService configService,
                                 LogisticsAnomalyService anomalyService,
                                 OutboxEventService outboxEventService,
                                 SecurityAuditService securityAuditService,
                                 PlatformTransactionManager transactionManager,
                                 @Value("${shopops.logistics.stall-scan-batch-size:100}") int batchSize) {
        this.logisticsRepository = logisticsRepository;
        this.orderRepository = orderRepository;
        this.configService = configService;
        this.anomalyService = anomalyService;
        this.outboxEventService = outboxEventService;
        this.securityAuditService = securityAuditService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.batchSize = Math.max(1, batchSize);
    }

    public int scanStalledLogistics(LocalDateTime now) {
        try (TraceContextScope ignored = TraceContextScope.ensure("sched-logistics-stall")) {
            List<LogisticsRow> candidates = logisticsRepository.findStallCandidates(batchSize);
            Map<String, LogisticsConfigService.StallConfig> configCache = new HashMap<>();
            int detected = 0;
            for (LogisticsRow candidate : candidates) {
                LogisticsConfigService.StallConfig config = configCache.computeIfAbsent(
                        candidate.storeId(), configService::stallConfig);
                if (!isStalledCandidate(candidate, config, now)) {
                    continue;
                }
                Boolean changed = transactionTemplate.execute(tx ->
                        stallInTx(candidate.id(), config, now));
                if (Boolean.TRUE.equals(changed)) {
                    detected++;
                }
            }
            return detected;
        }
    }

    private boolean isStalledCandidate(LogisticsRow logistics,
                                       LogisticsConfigService.StallConfig config,
                                       LocalDateTime now) {
        if (LogisticsSupport.STATUS_DELIVERED.equals(logistics.status())
                || LogisticsSupport.STATUS_STALLED.equals(logistics.status())
                || LogisticsSupport.STATUS_EXCEPTION.equals(logistics.status())) {
            return false;
        }
        LocalDateTime lastTime = latestEffectiveTime(logistics);
        if (lastTime == null) {
            return false;
        }
        return Duration.between(lastTime, now).compareTo(Duration.ofHours(config.stallHours())) > 0;
    }

    private Boolean stallInTx(String logisticsId, LogisticsConfigService.StallConfig config,
                              LocalDateTime now) {
        LogisticsRow candidate = logisticsRepository.findById(logisticsId).orElse(null);
        if (candidate == null) {
            return false;
        }
        OrderRow order = orderRepository.findByIdForUpdate(candidate.orderId()).orElse(null);
        if (order == null || !"SHIPPED".equals(order.status())) {
            return false;
        }
        LogisticsRow logistics = logisticsRepository.findByIdForUpdate(logisticsId).orElse(null);
        if (logistics == null || LogisticsSupport.STATUS_DELIVERED.equals(logistics.status())
                || LogisticsSupport.STATUS_STALLED.equals(logistics.status())
                || LogisticsSupport.STATUS_EXCEPTION.equals(logistics.status())) {
            return false;
        }
        LogisticsEventRow latest = logisticsRepository.findLatestEventByLogisticsId(logistics.id())
                .orElse(null);
        LocalDateTime lastTime = latest != null ? latest.eventTime() : latestEffectiveTime(logistics);
        if (lastTime == null) {
            return false;
        }
        Duration duration = Duration.between(lastTime, now);
        if (duration.compareTo(Duration.ofHours(config.stallHours())) <= 0) {
            return false;
        }
        String oldStatus = logistics.status();
        int updated = logisticsRepository.updateStatus(logistics.id(), logistics.version(),
                LogisticsSupport.STATUS_STALLED, now);
        if (updated != 1) {
            return false;
        }
        String stallEventId = UuidV7.nextString();
        logisticsRepository.insertEventWithId(stallEventId, logistics.storeId(), logistics.id(),
                LogisticsSupport.STATUS_STALLED, "物流停滞", now,
                "stall:" + logistics.id() + ":" + stallEventId, now);
        Map<String, Object> outboxPayload = new LinkedHashMap<>();
        outboxPayload.put("logistics_id", logistics.id());
        outboxPayload.put("order_id", order.id());
        outboxPayload.put("status", LogisticsSupport.STATUS_STALLED);
        outboxPayload.put("event_time", LogisticsSupport.isoInstant(now));
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "logistics.updated",
                logistics.storeId(), "LOGISTICS", logistics.id(), logistics.version() + 1,
                outboxPayload, null));
        Map<String, Object> auditBefore = new LinkedHashMap<>();
        auditBefore.put("status", oldStatus);
        Map<String, Object> auditAfter = new LinkedHashMap<>();
        auditAfter.put("status", LogisticsSupport.STATUS_STALLED);
        auditAfter.put("event_code", "STALLED");
        auditAfter.put("event_time", LogisticsSupport.isoInstant(now));
        auditAfter.put("logistics_id", logistics.id());
        auditAfter.put("order_id", order.id());
        auditAfter.put("reason", "STALLED");
        securityAuditService.recordStore(logistics.storeId(), "SYSTEM", null, "LOGISTICS_STALL_SCAN",
                "LOGISTICS", logistics.id(), "LOGISTICS_UPDATED", auditBefore, auditAfter);

        String risk = "LOW";
        String priority = "P3";
        if (duration.compareTo(Duration.ofHours(config.highDurationHours())) >= 0) {
            risk = "HIGH";
            priority = "P1";
        } else if (duration.compareTo(Duration.ofHours(config.mediumDurationHours())) >= 0) {
            risk = "MEDIUM";
            priority = "P2";
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("logistics_id", logistics.id());
        evidence.put("tracking_no", logistics.trackingNo());
        evidence.put("order_id", order.id());
        evidence.put("status", LogisticsSupport.STATUS_STALLED);
        evidence.put("last_event_time", LogisticsSupport.isoInstant(lastTime));
        evidence.put("last_event_code", latest == null ? null : latest.eventCode());
        evidence.put("stall_hours", config.stallHours());
        evidence.put("duration", duration.toSeconds());
        evidence.put("duration_hours", duration.toMinutes() / 60.0);
        evidence.put("risk_level", risk);
        evidence.put("priority", priority);
        anomalyService.recordStalled(logistics.storeId(), order.id(), evidence, risk, priority,
                "LOGISTICS_STALL_SCAN", now);
        return true;
    }

    private LocalDateTime latestEffectiveTime(LogisticsRow logistics) {
        LogisticsEventRow latest = logisticsRepository.findLatestEventByLogisticsId(logistics.id())
                .orElse(null);
        if (latest != null) {
            return latest.eventTime();
        }
        return logistics.shippedAt() != null ? logistics.shippedAt() : logistics.createdAt();
    }
}
