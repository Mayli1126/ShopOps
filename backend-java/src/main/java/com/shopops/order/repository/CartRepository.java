package com.shopops.order.repository;

import com.shopops.order.repository.OrderRows.CartItemJoinRow;
import com.shopops.order.repository.OrderRows.CartRow;
import com.shopops.order.repository.OrderRows.SkuLookupRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class CartRepository {
    private static final String CART_ITEM_SELECT =
            "SELECT ci.id, ci.cart_id, ci.store_id, ci.sku_id, ci.quantity, ci.selected, "
                    + "ci.created_at, ps.product_id, p.title, p.status AS product_status, "
                    + "p.deleted_at AS product_deleted_at, ps.status AS sku_status, "
                    + "ps.deleted_at AS sku_deleted_at, ps.spec_json, ps.price_cents, "
                    + "p.images_json, i.on_hand, i.reserved, i.locked "
                    + "FROM cart_items ci JOIN carts c ON c.id = ci.cart_id "
                    + "LEFT JOIN product_skus ps ON ps.id = ci.sku_id AND ps.store_id = ci.store_id "
                    + "LEFT JOIN products p ON p.id = ps.product_id AND p.store_id = ci.store_id "
                    + "LEFT JOIN inventory i ON i.sku_id = ci.sku_id AND i.store_id = ci.store_id ";

    private static final RowMapper<CartItemJoinRow> ITEM_MAPPER = (rs, rowNum) -> new CartItemJoinRow(
            rs.getString("id"),
            rs.getString("cart_id"),
            rs.getString("store_id"),
            rs.getString("sku_id"),
            rs.getInt("quantity"),
            rs.getBoolean("selected"),
            toLocal(rs.getTimestamp("created_at")),
            rs.getString("product_id"),
            rs.getString("title"),
            rs.getString("product_status"),
            toLocal(rs.getTimestamp("product_deleted_at")),
            rs.getString("sku_status"),
            toLocal(rs.getTimestamp("sku_deleted_at")),
            rs.getString("spec_json"),
            nullableLong(rs.getObject("price_cents")),
            rs.getString("images_json"),
            nullableLong(rs.getObject("on_hand")),
            nullableLong(rs.getObject("reserved")),
            nullableLong(rs.getObject("locked")));

    private final JdbcTemplate jdbcTemplate;

    public CartRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<CartRow> findCart(String userId, String storeId) {
        return jdbcTemplate.query(
                        "SELECT id, store_id, user_id, created_at FROM carts "
                                + "WHERE user_id = ? AND store_id = ?",
                        (rs, rowNum) -> new CartRow(
                                rs.getString("id"),
                                rs.getString("store_id"),
                                rs.getString("user_id"),
                                toLocal(rs.getTimestamp("created_at"))),
                        userId, storeId)
                .stream().findFirst();
    }

    public void insertCart(String id, String userId, String storeId, LocalDateTime now) {
        jdbcTemplate.update(
                "INSERT INTO carts (id, store_id, user_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?)",
                id, storeId, userId, Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    public List<CartItemJoinRow> listItemsByCart(String cartId) {
        return jdbcTemplate.query(
                CART_ITEM_SELECT + "WHERE ci.cart_id = ? ORDER BY ci.created_at ASC, ci.id ASC",
                ITEM_MAPPER, cartId);
    }

    public Optional<CartItemJoinRow> findItemByIdAndUser(String itemId, String userId) {
        return jdbcTemplate.query(
                        CART_ITEM_SELECT + "WHERE ci.id = ? AND c.user_id = ?",
                        ITEM_MAPPER, itemId, userId)
                .stream().findFirst();
    }

    public Optional<CartItemJoinRow> findItemByCartAndSku(String cartId, String skuId) {
        return jdbcTemplate.query(
                        CART_ITEM_SELECT + "WHERE ci.cart_id = ? AND ci.sku_id = ?",
                        ITEM_MAPPER, cartId, skuId)
                .stream().findFirst();
    }

    public List<CartItemJoinRow> findItemsByIdsForUser(String userId, List<String> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", itemIds.stream().map(id -> "?").toList());
        List<Object> args = new ArrayList<>();
        args.add(userId);
        args.addAll(itemIds);
        return jdbcTemplate.query(
                CART_ITEM_SELECT + "WHERE c.user_id = ? AND ci.id IN (" + placeholders + ")",
                ITEM_MAPPER, args.toArray());
    }

    public Optional<SkuLookupRow> findSkuLookup(String skuId) {
        return jdbcTemplate.query(
                        "SELECT ps.id AS sku_id, ps.store_id, ps.product_id, ps.sku_code, "
                                + "ps.spec_json, ps.price_cents, ps.status AS sku_status, "
                                + "ps.deleted_at AS sku_deleted_at, p.title AS product_title, "
                                + "p.status AS product_status, p.deleted_at AS product_deleted_at, "
                                + "p.images_json, i.on_hand, i.reserved, i.locked "
                                + "FROM product_skus ps LEFT JOIN products p "
                                + "ON p.id = ps.product_id AND p.store_id = ps.store_id "
                                + "LEFT JOIN inventory i ON i.sku_id = ps.id AND i.store_id = ps.store_id "
                                + "WHERE ps.id = ?",
                        (rs, rowNum) -> new SkuLookupRow(
                                rs.getString("sku_id"),
                                rs.getString("store_id"),
                                rs.getString("product_id"),
                                rs.getString("sku_code"),
                                rs.getString("spec_json"),
                                rs.getLong("price_cents"),
                                rs.getString("sku_status"),
                                toLocal(rs.getTimestamp("sku_deleted_at")),
                                rs.getString("product_title"),
                                rs.getString("product_status"),
                                toLocal(rs.getTimestamp("product_deleted_at")),
                                rs.getString("images_json"),
                                nullableLong(rs.getObject("on_hand")),
                                nullableLong(rs.getObject("reserved")),
                                nullableLong(rs.getObject("locked"))),
                        skuId)
                .stream().findFirst();
    }

    public void insertItem(String id, String cartId, String storeId, String skuId, int quantity,
                           boolean selected, LocalDateTime now) {
        jdbcTemplate.update(
                "INSERT INTO cart_items (id, cart_id, store_id, sku_id, quantity, selected, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                id, cartId, storeId, skuId, quantity, selected,
                Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    public int updateItem(String id, int quantity, boolean selected, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE cart_items SET quantity = ?, selected = ?, updated_at = ? WHERE id = ?",
                quantity, selected, Timestamp.valueOf(now), id);
    }

    public int deleteItem(String id) {
        return jdbcTemplate.update("DELETE FROM cart_items WHERE id = ?", id);
    }

    public int deleteItems(List<String> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) {
            return 0;
        }
        String placeholders = String.join(",", itemIds.stream().map(id -> "?").toList());
        return jdbcTemplate.update(
                "DELETE FROM cart_items WHERE id IN (" + placeholders + ")", itemIds.toArray());
    }

    private static Long nullableLong(Object value) {
        if (value == null) {
            return null;
        }
        return ((Number) value).longValue();
    }

    private static LocalDateTime toLocal(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }
}
