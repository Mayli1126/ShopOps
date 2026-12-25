package com.shopops.aftersales.service;

import com.shopops.aftersales.dto.RefundableItemResponse;
import com.shopops.aftersales.repository.RefundItemRepository;
import com.shopops.aftersales.repository.RefundRepository;
import com.shopops.aftersales.repository.RefundRows.OccupiedRefundItemRow;
import com.shopops.aftersales.repository.RefundRows.RefundRow;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderItemRow;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Computes D24 Order.refund_eligible/refundable_cents/refund_window_ends_at/refundable_items. */
@Service
public class OrderRefundSummaryService {
    private static final Set<String> RETURN_STATES = Set.of("SHIPPED", "DELIVERED", "COMPLETED");

    private final OrderRepository orderRepository;
    private final RefundRepository refundRepository;
    private final RefundItemRepository refundItemRepository;
    private final RefundConfigService configService;

    public OrderRefundSummaryService(OrderRepository orderRepository,
                                     RefundRepository refundRepository,
                                     RefundItemRepository refundItemRepository,
                                     RefundConfigService configService) {
        this.orderRepository = orderRepository;
        this.refundRepository = refundRepository;
        this.refundItemRepository = refundItemRepository;
        this.configService = configService;
    }

    public OrderRefundSummary summarize(OrderRow order, List<OrderItemRow> providedItems,
                                        boolean detail, LocalDateTime now) {
        List<OrderItemRow> items = providedItems != null ? providedItems
                : orderRepository.listOrderItems(order.id());
        List<RefundRow> refunds = refundRepository.listByOrderId(order.id());
        List<OccupiedRefundItemRow> occupiedRows = refundItemRepository.listOccupiedByOrderId(order.id());
        Set<String> occupiedItemIds = new HashSet<>();
        for (OccupiedRefundItemRow row : occupiedRows) {
            occupiedItemIds.add(row.orderItemId());
        }
        long occupiedAmount = 0L;
        for (RefundRow refund : refunds) {
            if (RefundSupport.OCCUPYING_STATUSES.contains(refund.status())) {
                occupiedAmount += refund.amountCents();
            }
        }
        long refundableCents = Math.max(0L, order.payableCents() - occupiedAmount);
        LocalDateTime anchor = order.deliveredAt() != null ? order.deliveredAt() : order.completedAt();
        boolean returnState = RETURN_STATES.contains(order.status());
        LocalDateTime windowEndsAt = (returnState && anchor != null)
                ? anchor.plusDays(configService.returnWindowDays(order.storeId())) : null;
        boolean windowOpen;
        if ("PAID".equals(order.status())) {
            windowOpen = true;
        } else if (returnState) {
            if (windowEndsAt != null) {
                windowOpen = !now.isAfter(windowEndsAt);
            } else {
                windowOpen = "SHIPPED".equals(order.status()) && anchor == null;
            }
        } else {
            windowOpen = false;
        }
        boolean orderStateAllowsRefund = "PAID".equals(order.status()) || returnState;
        List<RefundableItemResponse> refundableItems = new ArrayList<>();
        if (orderStateAllowsRefund && windowOpen) {
            for (OrderItemRow item : items) {
                if (!occupiedItemIds.contains(item.id())) {
                    refundableItems.add(new RefundableItemResponse(item.id(), item.quantity(),
                            item.paidAmountCents()));
                }
            }
        }
        boolean refundEligible = false;
        if (!refundableItems.isEmpty()) {
            if ("PAID".equals(order.status())) {
                refundEligible = refundableItems.size() == items.size() && !items.isEmpty()
                        && refundableCents >= order.payableCents();
            } else if (returnState) {
                refundEligible = windowOpen;
            }
        }
        return new OrderRefundSummary(refundEligible, refundableCents,
                detail ? windowEndsAt : null,
                detail ? refundableItems : null);
    }

    public record OrderRefundSummary(
            boolean refundEligible,
            long refundableCents,
            LocalDateTime refundWindowEndsAt,
            List<RefundableItemResponse> refundableItems) {
    }
}
