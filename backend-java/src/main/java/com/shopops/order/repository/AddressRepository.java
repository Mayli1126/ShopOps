package com.shopops.order.repository;

import com.shopops.order.repository.OrderRows.AddressRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class AddressRepository {
    private static final RowMapper<AddressRow> ROW_MAPPER = (rs, rowNum) -> new AddressRow(
            rs.getString("id"),
            rs.getString("user_id"),
            rs.getString("recipient"),
            rs.getString("phone"),
            rs.getString("province"),
            rs.getString("city"),
            rs.getString("district"),
            rs.getString("detail"),
            rs.getBoolean("is_default"),
            toLocal(rs.getTimestamp("created_at")),
            toLocal(rs.getTimestamp("deleted_at")));

    private final JdbcTemplate jdbcTemplate;

    public AddressRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public long countActiveByUser(String userId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_addresses WHERE user_id = ? AND deleted_at IS NULL",
                Long.class, userId);
        return count == null ? 0L : count;
    }

    public List<AddressRow> listActiveByUser(String userId, int limit, long offset) {
        return jdbcTemplate.query(
                "SELECT id, user_id, recipient, phone, province, city, district, detail, "
                        + "is_default, created_at, deleted_at FROM user_addresses "
                        + "WHERE user_id = ? AND deleted_at IS NULL "
                        + "ORDER BY is_default DESC, created_at DESC, id ASC LIMIT ? OFFSET ?",
                ROW_MAPPER, userId, limit, offset);
    }

    public Optional<AddressRow> findActiveByIdAndUser(String id, String userId) {
        return jdbcTemplate.query(
                        "SELECT id, user_id, recipient, phone, province, city, district, detail, "
                                + "is_default, created_at, deleted_at FROM user_addresses "
                                + "WHERE id = ? AND user_id = ? AND deleted_at IS NULL",
                        ROW_MAPPER, id, userId)
                .stream().findFirst();
    }

    public void insert(String id, String userId, String recipient, String phone, String province,
                       String city, String district, String detail, boolean isDefault,
                       LocalDateTime now) {
        jdbcTemplate.update(
                "INSERT INTO user_addresses (id, user_id, recipient, phone, province, city, district, "
                        + "detail, is_default, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, userId, recipient, phone, province, city, district, detail, isDefault,
                Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    public void update(String id, String userId, String recipient, String phone, String province,
                       String city, String district, String detail, boolean isDefault,
                       LocalDateTime now) {
        jdbcTemplate.update(
                "UPDATE user_addresses SET recipient = ?, phone = ?, province = ?, city = ?, "
                        + "district = ?, detail = ?, is_default = ?, updated_at = ? "
                        + "WHERE id = ? AND user_id = ? AND deleted_at IS NULL",
                recipient, phone, province, city, district, detail, isDefault,
                Timestamp.valueOf(now), id, userId);
    }

    public void clearDefaults(String userId, LocalDateTime now) {
        jdbcTemplate.update(
                "UPDATE user_addresses SET is_default = FALSE, updated_at = ? "
                        + "WHERE user_id = ? AND deleted_at IS NULL AND is_default = TRUE",
                Timestamp.valueOf(now), userId);
    }

    public void setDefault(String id, String userId, LocalDateTime now) {
        jdbcTemplate.update(
                "UPDATE user_addresses SET is_default = TRUE, updated_at = ? "
                        + "WHERE id = ? AND user_id = ? AND deleted_at IS NULL",
                Timestamp.valueOf(now), id, userId);
    }

    public void softDelete(String id, String userId, LocalDateTime now) {
        jdbcTemplate.update(
                "UPDATE user_addresses SET deleted_at = ?, is_default = FALSE, updated_at = ? "
                        + "WHERE id = ? AND user_id = ? AND deleted_at IS NULL",
                Timestamp.valueOf(now), Timestamp.valueOf(now), id, userId);
    }

    private static LocalDateTime toLocal(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }
}
