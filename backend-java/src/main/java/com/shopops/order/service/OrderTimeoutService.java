package com.shopops.order.service;

import com.shopops.common.trace.TraceContextScope;
import com.shopops.order.repository.OrderRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/** Scans expired PENDING_PAYMENT orders and cancels/releases each in its own transaction. */
@Service
public class OrderTimeoutService {
    private final OrderRepository orderRepository;
    private final OrderService orderService;
    private final int batchSize;

    public OrderTimeoutService(OrderRepository orderRepository,
                               OrderService orderService,
                               @Value("${shopops.order.timeout-scan-batch-size:100}") int batchSize) {
        this.orderRepository = orderRepository;
        this.orderService = orderService;
        this.batchSize = Math.max(1, batchSize);
    }

    public int scanExpiredOrders(LocalDateTime now) {
        try (TraceContextScope ignored = TraceContextScope.ensure("sched-order-timeout")) {
            int cancelled = 0;
            int guard = 0;
            while (guard < 100) {
                List<String> ids = orderRepository.findExpiredPendingIds(now, batchSize);
                if (ids.isEmpty()) {
                    break;
                }
                for (String id : ids) {
                    if (orderService.cancelExpiredOrder(id, now)) {
                        cancelled++;
                    }
                }
                guard++;
                if (ids.size() < batchSize) {
                    break;
                }
            }
            return cancelled;
        }
    }
}
