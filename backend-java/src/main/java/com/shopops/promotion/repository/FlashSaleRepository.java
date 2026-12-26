package com.shopops.promotion.repository;

import com.shopops.promotion.repository.PromotionRows.FlashActivityRow;
import com.shopops.promotion.repository.PromotionRows.FlashItemRow;
import com.shopops.promotion.repository.PromotionRows.FlashRecordRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class FlashSaleRepository {
    private static final String ACTIVITY_COLUMNS =
            "id, store_id, name, status, start_at, end_at, approval_id, version, created_by, "
                    + "created_at, updated_at";
    private static final String ITEM_COLUMNS =
            "id, activity_id, store_id, sku_id, sale_price_cents, activity_stock, remaining_stock, "
                    + "per_user_limit, allow_coupon, sold_out_at, version";
    private static final String RECORD_COLUMNS =
            "id, store_id, activity_id, activity_item_id, user_id, quantity, status, order_id, "
                    + "idempotency_key, version, created_at";

    private static final RowMapper<FlashActivityRow> ACTIVITY_MAPPER = (rs, rowNum) ->
            new FlashActivityRow(
                    rs.getString("id"), rs.getString("store_id"), rs.getString("name"),
                    rs.getString("status"), local(rs.getTimestamp("start_at")),
                    local(rs.getTimestamp("end_at")), rs.getString("approval_id"),
                    rs.getLong("version"), rs.getString("created_by"),
                    local(rs.getTimestamp("created_at")), local(rs.getTimestamp("updated_at")));

    private static final RowMapper<FlashItemRow> ITEM_MAPPER = (rs, rowNum) ->
            new FlashItemRow(
                    rs.getString("id"), rs.getString("activity_id"), rs.getString("store_id"),
                    rs.getString("sku_id"), rs.getLong("sale_price_cents"),
                    rs.getInt("activity_stock"), rs.getInt("remaining_stock"),
                    rs.getInt("per_user_limit"), rs.getBoolean("allow_coupon"),
                    local(rs.getTimestamp("sold_out_at")), rs.getLong("version"));

    private static final RowMapper<FlashRecordRow> RECORD_MAPPER = (rs, rowNum) ->
            new FlashRecordRow(
                    rs.getString("id"), rs.getString("store_id"), rs.getString("activity_id"),
                    rs.getString("activity_item_id"), rs.getString("user_id"),
                    rs.getInt("quantity"), rs.getString("status"), rs.getString("order_id"),
                    rs.getString("idempotency_key"), rs.getLong("version"),
                    local(rs.getTimestamp("created_at")));

    private final JdbcTemplate jdbcTemplate;

    public FlashSaleRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insertActivity(FlashActivityRow row) {
        jdbcTemplate.update(
                "INSERT INTO flash_sale_activities (id, store_id, name, status, start_at, end_at, "
                        + "approval_id, version, created_by, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.storeId(), row.name(), row.status(), ts(row.startAt()),
                ts(row.endAt()), row.approvalId(), row.version(), row.createdBy(),
                ts(row.createdAt()), ts(row.updatedAt()));
    }

    public void insertItem(FlashItemRow row) {
        jdbcTemplate.update(
                "INSERT INTO flash_sale_items (id, activity_id, store_id, sku_id, sale_price_cents, "
                        + "activity_stock, remaining_stock, per_user_limit, allow_coupon, sold_out_at, "
                        + "version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(3), NOW(3))",
                row.id(), row.activityId(), row.storeId(), row.skuId(), row.salePriceCents(),
                row.activityStock(), row.remainingStock(), row.perUserLimit(), row.allowCoupon(),
                ts(row.soldOutAt()), row.version());
    }

    public Optional<FlashActivityRow> findActivityById(String id) {
        return jdbcTemplate.query(
                "SELECT " + ACTIVITY_COLUMNS + " FROM flash_sale_activities WHERE id = ?",
                ACTIVITY_MAPPER, id).stream().findFirst();
    }

    public Optional<FlashActivityRow> findActivityByIdForUpdate(String id) {
        return jdbcTemplate.query(
                "SELECT " + ACTIVITY_COLUMNS + " FROM flash_sale_activities WHERE id = ? FOR UPDATE",
                ACTIVITY_MAPPER, id).stream().findFirst();
    }

    public Optional<FlashItemRow> findItemById(String id) {
        return jdbcTemplate.query(
                "SELECT " + ITEM_COLUMNS + " FROM flash_sale_items WHERE id = ?",
                ITEM_MAPPER, id).stream().findFirst();
    }

    public Optional<FlashItemRow> findItemByIdForUpdate(String id) {
        return jdbcTemplate.query(
                "SELECT " + ITEM_COLUMNS + " FROM flash_sale_items WHERE id = ? FOR UPDATE",
                ITEM_MAPPER, id).stream().findFirst();
    }

    public Optional<FlashItemRow> findItemByActivitySkuForUpdate(String activityId, String skuId) {
        return jdbcTemplate.query(
                "SELECT " + ITEM_COLUMNS + " FROM flash_sale_items "
                        + "WHERE activity_id = ? AND sku_id = ? FOR UPDATE",
                ITEM_MAPPER, activityId, skuId).stream().findFirst();
    }

    public List<FlashItemRow> listItems(String activityId) {
        return jdbcTemplate.query(
                "SELECT " + ITEM_COLUMNS + " FROM flash_sale_items WHERE activity_id = ? "
                        + "ORDER BY id ASC", ITEM_MAPPER, activityId);
    }

    public Optional<FlashItemRow> findActiveItemForSku(String storeId, String skuId,
                                                       LocalDateTime now) {
        return jdbcTemplate.query(
                "SELECT i.id, i.activity_id, i.store_id, i.sku_id, i.sale_price_cents, "
                        + "i.activity_stock, i.remaining_stock, i.per_user_limit, i.allow_coupon, "
                        + "i.sold_out_at, i.version FROM flash_sale_items i "
                        + "JOIN flash_sale_activities a ON a.id = i.activity_id "
                        + "WHERE i.store_id = ? AND i.sku_id = ? AND a.status = 'ACTIVE' "
                        + "AND a.start_at <= ? AND a.end_at > ? AND i.remaining_stock > 0 "
                        + "ORDER BY a.start_at ASC, i.id ASC LIMIT 1",
                ITEM_MAPPER, storeId, skuId, ts(now), ts(now)).stream().findFirst();
    }

    public long countActivities(String storeId, String status) {
        Filter filter = filter(storeId, status);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flash_sale_activities WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        return count == null ? 0L : count;
    }

    public List<FlashActivityRow> listActivities(String storeId, String status, String sort,
                                                  int limit, long offset) {
        Filter filter = filter(storeId, status);
        String order = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC" : "ORDER BY created_at DESC, id ASC";
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbcTemplate.query(
                "SELECT " + ACTIVITY_COLUMNS + " FROM flash_sale_activities WHERE "
                        + filter.where() + " " + order + " LIMIT ? OFFSET ?",
                ACTIVITY_MAPPER, args.toArray());
    }

    public long countPublicActivities(String storeId, LocalDateTime now) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flash_sale_activities WHERE store_id = ? "
                        + "AND status IN ('SCHEDULED','ACTIVE','PAUSED') AND end_at > ?",
                Long.class, storeId, ts(now));
        return count == null ? 0L : count;
    }

    public List<FlashActivityRow> listPublicActivities(String storeId, LocalDateTime now,
                                                       String sort, int limit, long offset) {
        String order = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC" : "ORDER BY created_at DESC, id ASC";
        return jdbcTemplate.query(
                "SELECT " + ACTIVITY_COLUMNS + " FROM flash_sale_activities WHERE store_id = ? "
                        + "AND status IN ('SCHEDULED','ACTIVE','PAUSED') AND end_at > ? "
                        + order + " LIMIT ? OFFSET ?",
                ACTIVITY_MAPPER, storeId, ts(now), limit, offset);
    }

    public int updateActivityTerms(String id, long expectedVersion, String name,
                                   LocalDateTime startAt, LocalDateTime endAt, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE flash_sale_activities SET name = ?, start_at = ?, end_at = ?, "
                        + "status = 'DRAFT', approval_id = NULL, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ? AND status IN ('DRAFT','REJECTED')",
                name, ts(startAt), ts(endAt), ts(now), id, expectedVersion);
    }

    public int updateActivityStatus(String id, long expectedVersion, String fromStatus,
                                    String toStatus, String approvalId, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE flash_sale_activities SET status = ?, "
                        + "approval_id = COALESCE(?, approval_id), version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ? AND status = ?",
                toStatus, approvalId, ts(now), id, expectedVersion, fromStatus);
    }

    public int updateActivityStatusByStatuses(String id, List<String> fromStatuses,
                                              String toStatus, LocalDateTime now) {
        if (fromStatuses.isEmpty()) {
            return 0;
        }
        String placeholders = String.join(",", fromStatuses.stream().map(s -> "?").toList());
        List<Object> args = new ArrayList<>();
        args.add(toStatus);
        args.add(ts(now));
        args.add(id);
        args.addAll(fromStatuses);
        return jdbcTemplate.update(
                "UPDATE flash_sale_activities SET status = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND status IN (" + placeholders + ")",
                args.toArray());
    }

    public int deleteItems(String activityId) {
        return jdbcTemplate.update("DELETE FROM flash_sale_items WHERE activity_id = ?", activityId);
    }

    public int bumpActivityVersion(String id, long expectedVersion, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE flash_sale_activities SET version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ?",
                ts(now), id, expectedVersion);
    }

    public int decrementRemainingStock(String itemId, int quantity, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE flash_sale_items SET remaining_stock = remaining_stock - ?, "
                        + "sold_out_at = CASE WHEN remaining_stock - ? = 0 AND sold_out_at IS NULL "
                        + "THEN ? ELSE sold_out_at END, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND remaining_stock >= ?",
                quantity, quantity, ts(now), ts(now), itemId, quantity);
    }

    public int setSoldOutAtIfFirst(String itemId, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE flash_sale_items SET sold_out_at = ? WHERE id = ? AND remaining_stock = 0 "
                        + "AND sold_out_at IS NULL", ts(now), itemId);
    }

    public int restoreRemainingStock(String itemId, int quantity, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE flash_sale_items SET remaining_stock = LEAST(activity_stock, remaining_stock + ?), "
                        + "version = version + 1, updated_at = ? WHERE id = ?",
                quantity, ts(now), itemId);
    }

    public int increaseItemStock(String itemId, long expectedItemVersion, int delta,
                                 LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE flash_sale_items SET activity_stock = activity_stock + ?, "
                        + "remaining_stock = remaining_stock + ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ?",
                delta, delta, ts(now), itemId, expectedItemVersion);
    }

    public int zeroRemainingStock(String itemId, int expectedRemaining, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE flash_sale_items SET remaining_stock = 0, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND remaining_stock >= ?",
                ts(now), itemId, expectedRemaining);
    }

    public List<FlashActivityRow> listByStatusAndStartBefore(String status, LocalDateTime now) {
        return jdbcTemplate.query(
                "SELECT " + ACTIVITY_COLUMNS + " FROM flash_sale_activities "
                        + "WHERE status = ? AND start_at <= ? AND end_at > ? ORDER BY start_at ASC",
                ACTIVITY_MAPPER, status, ts(now), ts(now));
    }

    public List<FlashActivityRow> listDueToEnd(LocalDateTime now) {
        return jdbcTemplate.query(
                "SELECT " + ACTIVITY_COLUMNS + " FROM flash_sale_activities "
                        + "WHERE status IN ('SCHEDULED','ACTIVE','PAUSED') AND end_at <= ? "
                        + "ORDER BY end_at ASC", ACTIVITY_MAPPER, ts(now));
    }

    public List<FlashActivityRow> listAllDueOrActive(LocalDateTime now) {
        return jdbcTemplate.query(
                "SELECT " + ACTIVITY_COLUMNS + " FROM flash_sale_activities "
                        + "WHERE status IN ('SCHEDULED','ACTIVE','PAUSED') AND (start_at <= ? OR end_at <= ?) "
                        + "ORDER BY start_at ASC", ACTIVITY_MAPPER, ts(now), ts(now));
    }

    public void insertRecord(FlashRecordRow row) {
        jdbcTemplate.update(
                "INSERT INTO flash_sale_records (id, store_id, activity_id, activity_item_id, "
                        + "user_id, quantity, status, order_id, idempotency_key, version, created_at, "
                        + "updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.storeId(), row.activityId(), row.activityItemId(), row.userId(),
                row.quantity(), row.status(), row.orderId(), row.idempotencyKey(), row.version(),
                ts(row.createdAt()), ts(row.createdAt()));
    }

    public Optional<FlashRecordRow> findRecordById(String id) {
        return jdbcTemplate.query(
                "SELECT " + RECORD_COLUMNS + " FROM flash_sale_records WHERE id = ?",
                RECORD_MAPPER, id).stream().findFirst();
    }

    public Optional<FlashRecordRow> findRecordByIdForUpdate(String id) {
        return jdbcTemplate.query(
                "SELECT " + RECORD_COLUMNS + " FROM flash_sale_records WHERE id = ? FOR UPDATE",
                RECORD_MAPPER, id).stream().findFirst();
    }

    public Optional<FlashRecordRow> findRecordByOrderId(String orderId) {
        return jdbcTemplate.query(
                "SELECT " + RECORD_COLUMNS + " FROM flash_sale_records WHERE order_id = ?",
                RECORD_MAPPER, orderId).stream().findFirst();
    }

    public int countUserActiveQuantity(String activityItemId, String userId) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(quantity), 0) FROM flash_sale_records "
                        + "WHERE activity_item_id = ? AND user_id = ? "
                        + "AND status IN ('PENDING_ORDER','ORDER_CREATED','PAID')",
                Integer.class, activityItemId, userId);
        return value == null ? 0 : value;
    }

    public List<FlashRecordRow> listRecordsByActivity(String activityId) {
        return jdbcTemplate.query(
                "SELECT " + RECORD_COLUMNS + " FROM flash_sale_records WHERE activity_id = ? "
                        + "ORDER BY created_at DESC, id ASC", RECORD_MAPPER, activityId);
    }

    public List<FlashRecordRow> listPendingRecords(int limit) {
        return jdbcTemplate.query(
                "SELECT " + RECORD_COLUMNS + " FROM flash_sale_records "
                        + "WHERE status = 'PENDING_ORDER' ORDER BY created_at ASC, id ASC LIMIT ?",
                RECORD_MAPPER, limit);
    }

    public int updateRecordStatus(String id, long expectedVersion, String fromStatus,
                                  String toStatus, String orderId, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE flash_sale_records SET status = ?, order_id = COALESCE(?, order_id), "
                        + "version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ? AND status = ?",
                toStatus, orderId, ts(now), id, expectedVersion, fromStatus);
    }

    public int updateRecordStatusOnly(String id, long expectedVersion, String fromStatus,
                                      String toStatus, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE flash_sale_records SET status = ?, version = version + 1, updated_at = ? "
                        + "WHERE id = ? AND version = ? AND status = ?",
                toStatus, ts(now), id, expectedVersion, fromStatus);
    }

    public int countRecords(String activityId, String status) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flash_sale_records WHERE activity_id = ? AND status = ?",
                Integer.class, activityId, status);
        return value == null ? 0 : value;
    }

    public int sumSoldQuantity(String activityId, String status) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(quantity), 0) FROM flash_sale_records "
                        + "WHERE activity_id = ? AND status = ?", Integer.class, activityId, status);
        return value == null ? 0 : value;
    }

    public List<FlashItemRow> listItemsByStoreForRisk(String storeId) {
        return jdbcTemplate.query(
                "SELECT " + ITEM_COLUMNS + " FROM flash_sale_items WHERE store_id = ? ORDER BY id ASC",
                ITEM_MAPPER, storeId);
    }

    private static Filter filter(String storeId, String status) {
        StringBuilder where = new StringBuilder("store_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(storeId);
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status);
        }
        return new Filter(where.toString(), args);
    }

    private static Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private record Filter(String where, List<Object> args) {
    }
}
