package com.shopops.logistics.service;

import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.trace.TraceContextScope;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Auto-complete scanner (D23 Q13): DELIVERED orders whose delivered_at + order_auto_complete_days
 * <= now transition to COMPLETED via per-order CAS with order.completed Outbox + audit.
 */
@Service
public class OrderAutoCompleteService {
    private static final String SOURCE = "ORDER_AUTO_COMPLETE";

    private final OrderRepository orderRepository;
    private final LogisticsConfigService configService;
    private final OutboxEventService outboxEventService;
    private final SecurityAuditService securityAuditService;
    private final TransactionTemplate transactionTemplate;
    private final int batchSize;

    public OrderAutoCompleteService(OrderRepository orderRepository,
                                    LogisticsConfigService configService,
                                    OutboxEventService outboxEventService,
                                    SecurityAuditService securityAuditService,
                                    PlatformTransactionManager transactionManager,
                                    @Value("${shopops.logistics.auto-complete-scan-batch-size:100}")
                                    int batchSize) {
        this.orderRepository = orderRepository;
        this.configService = configService;
        this.outboxEventService = outboxEventService;
        this.securityAuditService = securityAuditService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.batchSize = Math.max(1, batchSize);
    }

    public int scanAutoCompleteOrders(LocalDateTime now) {
        try (TraceContextScope ignored = TraceContextScope.ensure("sched-order-auto-complete")) {
            List<OrderRow> candidates = orderRepository.findDeliveredAutoCompleteCandidates(batchSize);
            int completed = 0;
            for (OrderRow candidate : candidates) {
                int days = configService.autoCompleteDays(candidate.storeId());
                if (!isDue(candidate, days, now)) {
                    continue;
                }
                Boolean changed = transactionTemplate.execute(tx -> completeInTx(candidate.id(), now));
                if (Boolean.TRUE.equals(changed)) {
                    completed++;
                }
            }
            return completed;
        }
    }

    private boolean isDue(OrderRow order, int days, LocalDateTime now) {
        return "DELIVERED".equals(order.status()) && order.deliveredAt() != null
                && !order.deliveredAt().plusDays(days).isAfter(now);
    }

    private Boolean completeInTx(String orderId, LocalDateTime now) {
        OrderRow order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null) {
            return false;
        }
        int days = configService.autoCompleteDays(order.storeId());
        if (!isDue(order, days, now)) {
            return false;
        }
        int updated = orderRepository.markCompleted(order.id(), order.version(), now, now);
        if (updated != 1) {
            return false;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("order_id", order.id());
        payload.put("completed_at", LogisticsSupport.isoInstant(now));
        payload.put("source", "AUTO_COMPLETE");
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(), "order.completed",
                order.storeId(), "ORDER", order.id(), order.version() + 1, payload, null));
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", "DELIVERED");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", "COMPLETED");
        after.put("completed_at", LogisticsSupport.isoInstant(now));
        after.put("source", "AUTO_COMPLETE");
        after.put("auto_complete_days", days);
        securityAuditService.recordStore(order.storeId(), "SYSTEM", null, SOURCE, "ORDER",
                order.id(), "ORDER_COMPLETED", before, after);
        return true;
    }

    /** Scheduler entry helper using current UTC time. */
    public int scanAutoCompleteOrders() {
        return scanAutoCompleteOrders(LocalDateTime.now(ZoneOffset.UTC));
    }
}
