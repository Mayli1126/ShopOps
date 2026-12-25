package com.shopops.store.repository;

import com.shopops.authz.StoreMembership;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class StoreMemberRepository {
    private static final RowMapper<StoreMemberRow> ROW_MAPPER = (rs, rowNum) -> new StoreMemberRow(
            rs.getString("id"),
            rs.getString("store_id"),
            rs.getString("user_id"),
            rs.getString("role"),
            rs.getString("status"),
            toLocal(rs.getTimestamp("created_at")),
            toLocal(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public StoreMemberRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(String id, String storeId, String userId, String role, String status,
                       LocalDateTime now) {
        jdbcTemplate.update(
                "INSERT INTO store_members (id, store_id, user_id, role, status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                id, storeId, userId, role, status, Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    public Optional<StoreMemberRow> findByStoreAndUser(String storeId, String userId) {
        return jdbcTemplate.query(
                        "SELECT id, store_id, user_id, role, status, created_at, updated_at "
                                + "FROM store_members WHERE store_id = ? AND user_id = ?",
                        ROW_MAPPER, storeId, userId)
                .stream().findFirst();
    }

    public List<StoreMemberRow> listByStore(String storeId, int limit, long offset) {
        return jdbcTemplate.query(
                "SELECT id, store_id, user_id, role, status, created_at, updated_at "
                        + "FROM store_members WHERE store_id = ? "
                        + "ORDER BY created_at ASC, id ASC LIMIT ? OFFSET ?",
                ROW_MAPPER, storeId, limit, offset);
    }

    public long countByStore(String storeId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM store_members WHERE store_id = ?", Long.class, storeId);
        return count == null ? 0L : count;
    }

    public int updateRoleStatus(String id, String role, String status, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE store_members SET role = ?, status = ?, updated_at = ? WHERE id = ?",
                role, status, Timestamp.valueOf(now), id);
    }

    public long countOtherActiveAdmins(String storeId, String excludedUserId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM store_members WHERE store_id = ? AND role = 'STORE_ADMIN' "
                        + "AND status = 'ACTIVE' AND user_id <> ?",
                Long.class, storeId, excludedUserId);
        return count == null ? 0L : count;
    }

    /**
     * Live active membership check: user ACTIVE/not deleted, member ACTIVE, store ACTIVE/not deleted.
     */
    public Optional<StoreMembership> findActiveMembership(String userId, String storeId) {
        return jdbcTemplate.query(
                        "SELECT m.user_id, m.store_id, s.name, m.role "
                                + "FROM store_members m JOIN stores s ON s.id = m.store_id "
                                + "JOIN users u ON u.id = m.user_id "
                                + "WHERE m.user_id = ? AND m.store_id = ? AND m.status = 'ACTIVE' "
                                + "AND s.status = 'ACTIVE' AND s.deleted_at IS NULL "
                                + "AND u.status = 'ACTIVE' AND u.deleted_at IS NULL",
                        (rs, rowNum) -> new StoreMembership(
                                rs.getString("user_id"),
                                rs.getString("store_id"),
                                rs.getString("name"),
                                rs.getString("role")),
                        userId, storeId)
                .stream().findFirst();
    }

    public List<StoreMembership> listActiveMembershipsForUser(String userId) {
        return jdbcTemplate.query(
                "SELECT m.user_id, m.store_id, s.name, m.role "
                        + "FROM store_members m JOIN stores s ON s.id = m.store_id "
                        + "JOIN users u ON u.id = m.user_id "
                        + "WHERE m.user_id = ? AND m.status = 'ACTIVE' AND s.status = 'ACTIVE' "
                        + "AND s.deleted_at IS NULL AND u.status = 'ACTIVE' AND u.deleted_at IS NULL "
                        + "ORDER BY s.created_at ASC, s.id ASC",
                (rs, rowNum) -> new StoreMembership(
                        rs.getString("user_id"),
                        rs.getString("store_id"),
                        rs.getString("name"),
                        rs.getString("role")),
                userId);
    }

    private static LocalDateTime toLocal(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }
}
