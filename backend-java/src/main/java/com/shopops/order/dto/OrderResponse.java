package com.shopops.order.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.aftersales.dto.RefundableItemResponse;

import java.time.LocalDateTime;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record OrderResponse(
        String id,
        String storeId,
        String userId,
        String orderSource,
        String status,
        String riskLevel,
        long totalItemCents,
        long discountCents,
        long freightCents,
        long payableCents,
        long refundedCents,
        String couponId,
        long couponDiscountCents,
        JsonNode shippingAddressJson,
        LocalDateTime paymentDeadlineAt,
        LocalDateTime paidAt,
        LocalDateTime shippedAt,
        LocalDateTime deliveredAt,
        LocalDateTime completedAt,
        LocalDateTime cancelledAt,
        String cancelReason,
        long version,
        List<OrderItemResponse> items,
        List<Object> payments,
        List<Object> refunds,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        @JsonInclude(JsonInclude.Include.ALWAYS) Object latestPayment,
        boolean hasActiveRefund,
        boolean refundEligible,
        long refundableCents,
        Object refundWindowEndsAt,
        List<RefundableItemResponse> refundableItems,
        List<Object> reviews) {
}
