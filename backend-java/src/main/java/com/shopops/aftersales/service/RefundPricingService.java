package com.shopops.aftersales.service;

import com.shopops.aftersales.repository.RefundRows.OccupiedRefundItemRow;
import com.shopops.aftersales.repository.RefundRows.RefundRow;
import com.shopops.order.repository.OrderRows.OrderItemRow;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** D24 refund eligibility, pricing and cumulative amount invariants (whole-item refunds only). */
@Service
public class RefundPricingService {
    private static final Set<String> RETURN_STATES = Set.of("SHIPPED", "DELIVERED", "COMPLETED");
    private static final Set<String> COMPENSATION_STATES = Set.of(
            "PAID", "SHIPPED", "DELIVERED", "COMPLETED");

    private final RefundConfigService configService;

    public RefundPricingService(RefundConfigService configService) {
        this.configService = configService;
    }

    public Quote quoteRefund(OrderRow order, List<OrderItemRow> orderItems, List<RefundRow> refunds,
                             List<OccupiedRefundItemRow> occupiedRows, String refundType,
                             List<String> requestedItemIds, String reasonCode, String excludeRefundId,
                             LocalDateTime now) {
        if (!RefundSupport.CONSUMER_REFUND_TYPES.contains(refundType)) {
            throw RefundSupport.refundNotEligible("不支持的退款类型");
        }
        Map<String, OrderItemRow> itemMap = new LinkedHashMap<>();
        for (OrderItemRow item : orderItems) {
            itemMap.put(item.id(), item);
        }
        if (requestedItemIds == null || requestedItemIds.isEmpty()) {
            throw RefundSupport.refundNotEligible("退款明细不能为空");
        }
        Set<String> selected = new HashSet<>();
        List<OrderItemRow> selectedItems = new ArrayList<>();
        for (String itemId : requestedItemIds) {
            if (itemId == null || !itemMap.containsKey(itemId)) {
                throw RefundSupport.refundNotEligible("订单明细不属于该订单");
            }
            if (!selected.add(itemId)) {
                throw RefundSupport.refundNotEligible("退款明细重复");
            }
            selectedItems.add(itemMap.get(itemId));
        }
        Set<String> occupiedItemIds = occupiedItemIds(occupiedRows, excludeRefundId);
        for (OrderItemRow item : selectedItems) {
            if (occupiedItemIds.contains(item.id())) {
                throw RefundSupport.refundNotEligible("订单明细存在进行中或已成功退款");
            }
        }
        long itemRefund;
        long freightRefund;
        long amount;
        if ("REFUND_ONLY".equals(refundType)) {
            if (!"PAID".equals(order.status()) || order.shippedAt() != null) {
                throw RefundSupport.refundNotEligible("仅未发货已支付订单可申请仅退款");
            }
            if (selected.size() != orderItems.size() || orderItems.isEmpty()) {
                throw RefundSupport.refundNotEligible("仅退款必须选择全部订单明细");
            }
            itemRefund = sumPaid(orderItems);
            freightRefund = order.freightCents();
            amount = itemRefund + freightRefund;
        } else {
            if (!RETURN_STATES.contains(order.status())) {
                throw RefundSupport.refundNotEligible("当前订单状态不可申请退货退款");
            }
            LocalDateTime anchor = order.deliveredAt() != null
                    ? order.deliveredAt() : order.completedAt();
            if (anchor == null) {
                if (!"SHIPPED".equals(order.status())) {
                    throw RefundSupport.refundNotEligible("缺少签收/完成时间，无法判断售后窗口");
                }
            } else {
                LocalDateTime windowEnd = anchor.plusDays(
                        configService.returnWindowDays(order.storeId()));
                if (now.isAfter(windowEnd)) {
                    throw RefundSupport.refundNotEligible("已超过售后退货窗口");
                }
            }
            itemRefund = sumPaid(selectedItems);
            if (RefundSupport.FREIGHT_REFUND_REASONS.contains(reasonCode)) {
                long occupiedFreight = 0L;
                for (RefundRow refund : refunds) {
                    if (excludeRefundId != null && excludeRefundId.equals(refund.id())) {
                        continue;
                    }
                    if (RefundSupport.OCCUPYING_STATUSES.contains(refund.status())) {
                        occupiedFreight += refund.freightRefundCents();
                    }
                }
                freightRefund = Math.max(0L, order.freightCents() - occupiedFreight);
            } else {
                freightRefund = 0L;
            }
            amount = itemRefund + freightRefund;
        }
        long occupiedAmount = occupiedAmount(refunds, excludeRefundId);
        if (occupiedAmount + amount > order.payableCents()) {
            throw RefundSupport.refundAmountExceeded("退款金额超过可退上限");
        }
        List<QuotedItem> quotedItems = new ArrayList<>();
        for (OrderItemRow item : selectedItems) {
            quotedItems.add(new QuotedItem(item.id(), item.quantity(), item.paidAmountCents()));
        }
        return new Quote(refundType, quotedItems, itemRefund, freightRefund, amount, reasonCode);
    }

    public void validateCompensation(OrderRow order, List<RefundRow> refunds, long amountCents,
                                     String excludeRefundId) {
        if (!COMPENSATION_STATES.contains(order.status())) {
            throw RefundSupport.refundNotEligible("当前订单状态不可申请补偿");
        }
        if (amountCents < 1) {
            throw RefundSupport.validation("amount_cents", "补偿金额必须大于 0");
        }
        long max = configService.compensationMaxCents(order.storeId());
        if (amountCents > max) {
            throw RefundSupport.refundAmountExceeded("补偿金额超过单次上限");
        }
        long occupiedAmount = occupiedAmount(refunds, excludeRefundId);
        if (occupiedAmount + amountCents > order.payableCents()) {
            throw RefundSupport.refundAmountExceeded("补偿金额超过可退上限");
        }
    }

    public Set<String> occupiedItemIds(List<OccupiedRefundItemRow> rows, String excludeRefundId) {
        Set<String> ids = new HashSet<>();
        for (OccupiedRefundItemRow row : rows) {
            if (excludeRefundId != null && excludeRefundId.equals(row.refundId())) {
                continue;
            }
            ids.add(row.orderItemId());
        }
        return ids;
    }

    private static long occupiedAmount(List<RefundRow> refunds, String excludeRefundId) {
        long sum = 0L;
        for (RefundRow refund : refunds) {
            if (excludeRefundId != null && excludeRefundId.equals(refund.id())) {
                continue;
            }
            if (RefundSupport.OCCUPYING_STATUSES.contains(refund.status())) {
                sum += refund.amountCents();
            }
        }
        return sum;
    }

    private static long sumPaid(List<OrderItemRow> items) {
        long sum = 0L;
        for (OrderItemRow item : items) {
            sum += item.paidAmountCents();
        }
        return sum;
    }

    public record Quote(
            String refundType,
            List<QuotedItem> items,
            long itemRefundCents,
            long freightRefundCents,
            long amountCents,
            String reasonCode) {
    }

    public record QuotedItem(String orderItemId, int quantity, long amountCents) {
    }
}
