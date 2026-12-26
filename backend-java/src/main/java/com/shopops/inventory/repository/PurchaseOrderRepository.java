package com.shopops.inventory.repository;

import com.shopops.inventory.repository.InventoryRows.PurchaseOrderRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class PurchaseOrderRepository {
    private static final String SELECT_BASE =
            "SELECT po.id, po.store_id, po.sku_id, po.quantity, po.received_quantity, po.status, "
                    + "po.approval_id, po.supplier, po.expected_at, po.created_by, po.version, "
                    + "po.created_at, po.updated_at, s.sku_code, p.title AS product_title "
                    + "FROM purchase_orders po "
                    + "LEFT JOIN product_skus s ON s.id = po.sku_id AND s.store_id = po.store_id "
                    + "LEFT JOIN products p ON p.id = s.product_id AND p.store_id = po.store_id ";
    private static final RowMapper<PurchaseOrderRow> MAPPER = (rs, rowNum) -> new PurchaseOrderRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("sku_id"),
            rs.getInt("quantity"),
            rs.getInt("received_quantity"),
            rs.getString("status"),
            rs.getString("approval_id"),
            rs.getString("supplier"),
            local(rs.getTimestamp("expected_at")),
            rs.getString("created_by"),
            rs.getLong("version"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")),
            rs.getString("sku_code"),
            rs.getString("product_title"));

    private final JdbcTemplate jdbcTemplate;

    public PurchaseOrderRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<PurchaseOrderRow> findById(String id) {
        return jdbcTemplate.query(SELECT_BASE + "WHERE po.id = ?", MAPPER, id).stream().findFirst();
    }

    public Optional<PurchaseOrderRow> findByIdForUpdate(String id) {
        return jdbcTemplate.query(
                        "SELECT id, store_id, sku_id, quantity, received_quantity, status, "
                                + "approval_id, supplier, expected_at, created_by, version, "
                                + "created_at, updated_at, NULL AS sku_code, NULL AS product_title "
                                + "FROM purchase_orders WHERE id = ? FOR UPDATE",
                        MAPPER, id).stream().findFirst();
    }

    public Optional<PurchaseOrderRow> findByApprovalId(String approvalId) {
        return jdbcTemplate.query(SELECT_BASE + "WHERE po.approval_id = ?", MAPPER, approvalId)
                .stream().findFirst();
    }

    public void insert(String id, String storeId, String skuId, int quantity, String approvalId,
                       String supplier, LocalDateTime expectedAt, String createdBy,
                       LocalDateTime now) {
        Timestamp ts = Timestamp.valueOf(now);
        jdbcTemplate.update(
                "INSERT INTO purchase_orders (id, store_id, sku_id, quantity, received_quantity, "
                        + "status, approval_id, supplier, expected_at, created_by, version, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, 0, 'ORDERED', ?, ?, ?, ?, 0, ?, ?)",
                id, storeId, skuId, quantity, approvalId, supplier,
                expectedAt == null ? null : Timestamp.valueOf(expectedAt), createdBy, ts, ts);
    }

    public int updateReceipt(String id, long expectedVersion, int newReceived, String newStatus,
                             LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE purchase_orders SET received_quantity = ?, status = ?, version = version + 1, "
                        + "updated_at = ? WHERE id = ? AND version = ? "
                        + "AND status IN ('ORDERED','PARTIALLY_RECEIVED') AND ? <= quantity",
                newReceived, newStatus, Timestamp.valueOf(now), id, expectedVersion, newReceived);
    }

    public void insertReceipt(String id, String storeId, String purchaseOrderId, int quantity,
                              String receivedBy, LocalDateTime receivedAt, String idempotencyKey,
                              String note) {
        Timestamp ts = Timestamp.valueOf(receivedAt);
        jdbcTemplate.update(
                "INSERT INTO purchase_order_receipts (id, store_id, purchase_order_id, quantity, "
                        + "received_by, received_at, idempotency_key, note, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, storeId, purchaseOrderId, quantity, receivedBy, ts, idempotencyKey, note, ts, ts);
    }

    public long count(String storeId, String status, String skuId) {
        Filter filter = filter(storeId, status, skuId);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM purchase_orders po WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    public List<PurchaseOrderRow> list(String storeId, String status, String skuId, String sort,
                                       int limit, long offset) {
        Filter filter = filter(storeId, status, skuId);
        String order = "created_at".equals(sort)
                ? "ORDER BY po.created_at ASC, po.id ASC" : "ORDER BY po.created_at DESC, po.id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(SELECT_BASE + "WHERE " + filter.where() + " " + order
                + " LIMIT ? OFFSET ?", MAPPER, args.toArray());
    }

    private static Filter filter(String storeId, String status, String skuId) {
        StringBuilder where = new StringBuilder("po.store_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        if (status != null) {
            where.append(" AND po.status = ?");
            args.add(status);
        }
        if (skuId != null) {
            where.append(" AND po.sku_id = ?");
            args.add(skuId);
        }
        return new Filter(where.toString(), args);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private record Filter(String where, List<Object> args) {
    }
}
