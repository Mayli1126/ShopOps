package com.shopops.order.repository;

import java.time.LocalDateTime;

/** Internal JDBC row records for T08 cart/address/order persistence. */
public final class OrderRows {
    private OrderRows() {
    }

    public record AddressRow(String id, String userId, String recipient, String phone,
                             String province, String city, String district, String detail,
                             boolean isDefault, LocalDateTime createdAt, LocalDateTime deletedAt) {
    }

    public record CartRow(String id, String storeId, String userId, LocalDateTime createdAt) {
    }

    public record CartItemJoinRow(String id, String cartId, String storeId, String skuId,
                                  int quantity, boolean selected, LocalDateTime createdAt,
                                  String productId, String title, String productStatus,
                                  LocalDateTime productDeletedAt, String skuStatus,
                                  LocalDateTime skuDeletedAt, String specJson, Long unitPriceCents,
                                  String imagesJson, Long onHand, Long reserved, Long locked) {
    }

    public record SkuLookupRow(String skuId, String storeId, String productId, String skuCode,
                               String specJson, long priceCents, String skuStatus,
                               LocalDateTime skuDeletedAt, String productTitle,
                               String productStatus, LocalDateTime productDeletedAt,
                               String imagesJson, Long onHand, Long reserved, Long locked) {
    }

    public record OrderRow(String id, String storeId, String userId, String orderSource,
                           String status, String riskLevel, long totalItemCents,
                           long discountCents, long freightCents, long payableCents,
                           long refundedCents, String couponId, long couponDiscountCents,
                           String shippingAddressJson, LocalDateTime paymentDeadlineAt,
                           LocalDateTime paidAt, LocalDateTime shippedAt,
                           LocalDateTime deliveredAt, LocalDateTime completedAt,
                           LocalDateTime cancelledAt, String cancelReason, long version,
                           LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record OrderItemRow(String id, String orderId, String storeId, String productId,
                               String skuId, String titleSnapshot, String specSnapshotJson,
                               long unitPriceCents, int quantity, long lineAmountCents,
                               long discountShareCents, long paidAmountCents,
                               String activityId, String flashSaleRecordId) {
    }
}
