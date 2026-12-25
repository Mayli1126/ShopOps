package com.shopops.logistics.repository;

import com.shopops.logistics.repository.ReviewRows.ReviewRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class ReviewRepository {
    private static final String COLUMNS = "id, store_id, order_id, order_item_id, product_id, sku_id, "
            + "user_id, rating, content, images_json, status, created_at, updated_at";
    private static final RowMapper<ReviewRow> MAPPER = (rs, rowNum) -> new ReviewRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("order_id"),
            rs.getString("order_item_id"),
            rs.getString("product_id"),
            rs.getString("sku_id"),
            rs.getString("user_id"),
            rs.getInt("rating"),
            rs.getString("content"),
            rs.getString("images_json"),
            rs.getString("status"),
            local(rs.getTimestamp("created_at")),
            local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public ReviewRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<ReviewRow> findByOrderItemId(String orderItemId) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM product_reviews WHERE order_item_id = ?",
                MAPPER, orderItemId).stream().findFirst();
    }

    public List<ReviewRow> listByOrderId(String orderId) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM product_reviews WHERE order_id = ? "
                        + "ORDER BY created_at ASC, id ASC",
                MAPPER, orderId);
    }

    public void insert(ReviewRow row) {
        jdbcTemplate.update(
                "INSERT INTO product_reviews (id, store_id, order_id, order_item_id, product_id, sku_id, "
                        + "user_id, rating, content, images_json, status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.storeId(), row.orderId(), row.orderItemId(), row.productId(),
                row.skuId(), row.userId(), row.rating(), row.content(), row.imagesJson(),
                row.status(), ts(row.createdAt()), ts(row.updatedAt()));
    }

    private static Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
