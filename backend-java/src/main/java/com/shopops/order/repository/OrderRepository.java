package com.shopops.order.repository;

import com.shopops.order.repository.OrderRows.OrderItemRow;
import com.shopops.order.repository.OrderRows.OrderRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class OrderRepository {
    private static final String ORDER_COLUMNS =
            "id, store_id, user_id, order_source, status, risk_level, total_item_cents, "
                    + "discount_cents, freight_cents, payable_cents, refunded_cents, coupon_id, "
                    + "coupon_discount_cents, shipping_address_json, payment_deadline_at, paid_at, "
                    + "shipped_at, delivered_at, completed_at, cancelled_at, cancel_reason, version, "
                    + "created_at, updated_at";

    private static final RowMapper<OrderRow> ORDER_MAPPER = (rs, rowNum) -> new OrderRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("user_id"),
            rs.getString("order_source"),
            rs.getString("status"),
            rs.getString("risk_level"),
            rs.getLong("total_item_cents"),
            rs.getLong("discount_cents"),
            rs.getLong("freight_cents"),
            rs.getLong("payable_cents"),
            rs.getLong("refunded_cents"),
            rs.getString("coupon_id"),
            rs.getLong("coupon_discount_cents"),
            rs.getString("shipping_address_json"),
            toLocal(rs.getTimestamp("payment_deadline_at")),
            toLocal(rs.getTimestamp("paid_at")),
            toLocal(rs.getTimestamp("shipped_at")),
            toLocal(rs.getTimestamp("delivered_at")),
            toLocal(rs.getTimestamp("completed_at")),
            toLocal(rs.getTimestamp("cancelled_at")),
            rs.getString("cancel_reason"),
            rs.getLong("version"),
            toLocal(rs.getTimestamp("created_at")),
            toLocal(rs.getTimestamp("updated_at")));

    private static final RowMapper<OrderItemRow> ITEM_MAPPER = (rs, rowNum) -> new OrderItemRow(
            rs.getString("id"),
            rs.getString("order_id"),
            rs.getString("store_id"),
            rs.getString("product_id"),
            rs.getString("sku_id"),
            rs.getString("title_snapshot"),
            rs.getString("spec_snapshot_json"),
            rs.getLong("unit_price_cents"),
            rs.getInt("quantity"),
            rs.getLong("line_amount_cents"),
            rs.getLong("discount_share_cents"),
            rs.getLong("paid_amount_cents"),
            rs.getString("activity_id"),
            rs.getString("flash_sale_record_id"));

    private final JdbcTemplate jdbcTemplate;

    public OrderRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insertOrder(OrderRow row) {
        jdbcTemplate.update(
                "INSERT INTO orders (id, store_id, user_id, order_source, status, risk_level, "
                        + "total_item_cents, discount_cents, freight_cents, payable_cents, refunded_cents, "
                        + "coupon_id, coupon_discount_cents, shipping_address_json, payment_deadline_at, "
                        + "paid_at, shipped_at, delivered_at, completed_at, cancelled_at, cancel_reason, "
                        + "version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.storeId(), row.userId(), row.orderSource(), row.status(), row.riskLevel(),
                row.totalItemCents(), row.discountCents(), row.freightCents(), row.payableCents(),
                row.refundedCents(), row.couponId(), row.couponDiscountCents(), row.shippingAddressJson(),
                ts(row.paymentDeadlineAt()), ts(row.paidAt()), ts(row.shippedAt()), ts(row.deliveredAt()),
                ts(row.completedAt()), ts(row.cancelledAt()), row.cancelReason(), row.version(),
                ts(row.createdAt()), ts(row.updatedAt()));
    }

    public void insertOrderItems(List<OrderItemRow> items) {
        if (items.isEmpty()) {
            return;
        }
        List<Object[]> args = new ArrayList<>();
        for (OrderItemRow item : items) {
            args.add(new Object[]{
                    item.id(), item.orderId(), item.storeId(), item.productId(), item.skuId(),
                    item.titleSnapshot(), item.specSnapshotJson(), item.unitPriceCents(),
                    item.quantity(), item.lineAmountCents(), item.discountShareCents(),
                    item.paidAmountCents(), item.activityId(), item.flashSaleRecordId()});
        }
        jdbcTemplate.batchUpdate(
                "INSERT INTO order_items (id, order_id, store_id, product_id, sku_id, title_snapshot, "
                        + "spec_snapshot_json, unit_price_cents, quantity, line_amount_cents, "
                        + "discount_share_cents, paid_amount_cents, activity_id, flash_sale_record_id, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(3), NOW(3))",
                args);
    }

    public Optional<OrderRow> findById(String orderId) {
        return jdbcTemplate.query(
                        "SELECT " + ORDER_COLUMNS + " FROM orders WHERE id = ?",
                        ORDER_MAPPER, orderId)
                .stream().findFirst();
    }

    public Optional<OrderRow> findOwnedById(String orderId, String userId) {
        return jdbcTemplate.query(
                        "SELECT " + ORDER_COLUMNS + " FROM orders WHERE id = ? AND user_id = ?",
                        ORDER_MAPPER, orderId, userId)
                .stream().findFirst();
    }

    public Optional<OrderRow> findByIdForUpdate(String orderId) {
        return jdbcTemplate.query(
                        "SELECT " + ORDER_COLUMNS + " FROM orders WHERE id = ? FOR UPDATE",
                        ORDER_MAPPER, orderId)
                .stream().findFirst();
    }

    public Optional<OrderRow> findOwnedByIdForUpdate(String orderId, String userId) {
        return jdbcTemplate.query(
                        "SELECT " + ORDER_COLUMNS + " FROM orders WHERE id = ? AND user_id = ? FOR UPDATE",
                        ORDER_MAPPER, orderId, userId)
                .stream().findFirst();
    }

    public List<OrderRow> listOwnedOrders(String userId, LocalDateTime from, LocalDateTime to,
                                          String status, String sort, int limit, long offset) {
        Filter filter = buildFilter(userId, from, to, status);
        String orderBy = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC"
                : "ORDER BY created_at DESC, id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + ORDER_COLUMNS + " FROM orders WHERE " + filter.where() + " " + orderBy
                        + " LIMIT ? OFFSET ?",
                ORDER_MAPPER, args.toArray());
    }

    public long countOwnedOrders(String userId, LocalDateTime from, LocalDateTime to, String status) {
        Filter filter = buildFilter(userId, from, to, status);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    public List<OrderItemRow> listOrderItems(String orderId) {
        return jdbcTemplate.query(
                "SELECT id, order_id, store_id, product_id, sku_id, title_snapshot, "
                        + "spec_snapshot_json, unit_price_cents, quantity, line_amount_cents, "
                        + "discount_share_cents, paid_amount_cents, activity_id, flash_sale_record_id "
                        + "FROM order_items WHERE order_id = ? ORDER BY id ASC",
                ITEM_MAPPER, orderId);
    }

    public int updateAddressSnapshot(String orderId, String userId, String addressJson,
                                     long expectedVersion, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE orders SET shipping_address_json = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND user_id = ? AND version = ? "
                        + "AND status IN ('PENDING_PAYMENT','PAID')",
                addressJson, ts(now), orderId, userId, expectedVersion);
    }

    public int cancelPendingOrder(String orderId, String userId, String reason, LocalDateTime now) {
        if (userId != null) {
            return jdbcTemplate.update(
                    "UPDATE orders SET status = 'CANCELLED', cancelled_at = ?, cancel_reason = ?, "
                            + "version = version + 1, updated_at = ? "
                            + "WHERE id = ? AND user_id = ? AND status = 'PENDING_PAYMENT'",
                    ts(now), reason, ts(now), orderId, userId);
        }
        return jdbcTemplate.update(
                "UPDATE orders SET status = 'CANCELLED', cancelled_at = ?, cancel_reason = ?, "
                        + "version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = 'PENDING_PAYMENT' AND payment_deadline_at <= ?",
                ts(now), reason, ts(now), orderId, ts(now));
    }

    public int markPaid(String orderId, long expectedVersion, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE orders SET status = 'PAID', paid_at = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = 'PENDING_PAYMENT' AND version = ?",
                ts(now), ts(now), orderId, expectedVersion);
    }

    public int markShipped(String orderId, long expectedVersion, LocalDateTime shippedAt,
                           LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE orders SET status = 'SHIPPED', shipped_at = ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND status = 'PAID' AND version = ?",
                ts(shippedAt), ts(now), orderId, expectedVersion);
    }

    public int markDelivered(String orderId, long expectedVersion, LocalDateTime deliveredAt,
                             LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE orders SET status = 'DELIVERED', delivered_at = ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND status = 'SHIPPED' AND version = ?",
                ts(deliveredAt), ts(now), orderId, expectedVersion);
    }

    public int markCompleted(String orderId, long expectedVersion, LocalDateTime completedAt,
                             LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE orders SET status = 'COMPLETED', completed_at = ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND status = 'DELIVERED' AND version = ?",
                ts(completedAt), ts(now), orderId, expectedVersion);
    }

    public int addRefundedCents(String orderId, long expectedVersion, long amountCents,
                                LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE orders SET refunded_cents = refunded_cents + ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND version = ? "
                        + "AND refunded_cents + ? <= payable_cents",
                amountCents, ts(now), orderId, expectedVersion, amountCents);
    }

    public int markCancelledByFullRefund(String orderId, long expectedVersion, long amountCents,
                                         String cancelReason, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE orders SET status = 'CANCELLED', refunded_cents = refunded_cents + ?, "
                        + "cancelled_at = ?, cancel_reason = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status = 'PAID' AND shipped_at IS NULL AND version = ? "
                        + "AND refunded_cents + ? <= payable_cents",
                amountCents, ts(now), cancelReason, ts(now), orderId, expectedVersion, amountCents);
    }

    public Optional<OrderItemRow> findOrderItem(String orderId, String orderItemId) {
        return jdbcTemplate.query(
                        "SELECT id, order_id, store_id, product_id, sku_id, title_snapshot, "
                                + "spec_snapshot_json, unit_price_cents, quantity, line_amount_cents, "
                                + "discount_share_cents, paid_amount_cents, activity_id, flash_sale_record_id "
                                + "FROM order_items WHERE order_id = ? AND id = ?",
                        ITEM_MAPPER, orderId, orderItemId)
                .stream().findFirst();
    }

    public List<OrderRow> listStoreOrders(String storeId, LocalDateTime from, LocalDateTime to,
                                          String status, String riskLevel, String sort,
                                          int limit, long offset) {
        Filter filter = buildStoreFilter(storeId, from, to, status, riskLevel);
        String orderBy = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC"
                : "ORDER BY created_at DESC, id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + ORDER_COLUMNS + " FROM orders WHERE " + filter.where() + " " + orderBy
                        + " LIMIT ? OFFSET ?",
                ORDER_MAPPER, args.toArray());
    }

    public long countStoreOrders(String storeId, LocalDateTime from, LocalDateTime to,
                                 String status, String riskLevel) {
        Filter filter = buildStoreFilter(storeId, from, to, status, riskLevel);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    public List<OrderRow> findDeliveredAutoCompleteCandidates(int limit) {
        return jdbcTemplate.query(
                "SELECT " + ORDER_COLUMNS + " FROM orders WHERE status = 'DELIVERED' "
                        + "AND delivered_at IS NOT NULL ORDER BY delivered_at ASC, id ASC LIMIT ?",
                ORDER_MAPPER, limit);
    }

    public List<String> findExpiredPendingIds(LocalDateTime now, int limit) {
        return jdbcTemplate.queryForList(
                "SELECT id FROM orders WHERE status = 'PENDING_PAYMENT' AND payment_deadline_at <= ? "
                        + "ORDER BY payment_deadline_at ASC, id ASC LIMIT ?",
                String.class, ts(now), limit);
    }

    private static Filter buildStoreFilter(String storeId, LocalDateTime from, LocalDateTime to,
                                            String status, String riskLevel) {
        StringBuilder where = new StringBuilder("store_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        if (from != null) {
            where.append(" AND created_at >= ?");
            args.add(ts(from));
        }
        if (to != null) {
            where.append(" AND created_at <= ?");
            args.add(ts(to));
        }
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status);
        }
        if (riskLevel != null) {
            where.append(" AND risk_level = ?");
            args.add(riskLevel);
        }
        return new Filter(where.toString(), args);
    }

    private static Filter buildFilter(String userId, LocalDateTime from, LocalDateTime to, String status) {
        StringBuilder where = new StringBuilder("user_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(userId);
        if (from != null) {
            where.append(" AND created_at >= ?");
            args.add(ts(from));
        }
        if (to != null) {
            where.append(" AND created_at <= ?");
            args.add(ts(to));
        }
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status);
        }
        return new Filter(where.toString(), args);
    }

    private static Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static LocalDateTime toLocal(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    private record Filter(String where, List<Object> args) {
    }
}
