package com.shopops.store.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class StoreRepository {
    private static final RowMapper<StoreRow> ROW_MAPPER = (rs, rowNum) -> new StoreRow(
            rs.getString("id"),
            rs.getString("owner_id"),
            rs.getString("name"),
            rs.getString("timezone"),
            rs.getString("status"),
            rs.getString("store_type"),
            rs.getString("seed_version"),
            rs.getString("eval_run_id"),
            toLocal(rs.getTimestamp("deleted_at")),
            toLocal(rs.getTimestamp("created_at")),
            toLocal(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public StoreRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<StoreRow> findById(String id) {
        return jdbcTemplate.query(
                        "SELECT id, owner_id, name, timezone, status, store_type, seed_version, "
                                + "eval_run_id, deleted_at, created_at, updated_at FROM stores WHERE id = ?",
                        ROW_MAPPER, id)
                .stream().findFirst();
    }

    public void insert(String id, String ownerId, String name, String timezone, String storeType,
                       LocalDateTime now) {
        jdbcTemplate.update(
                "INSERT INTO stores (id, owner_id, name, timezone, status, store_type, seed_version, "
                        + "eval_run_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE', ?, NULL, NULL, ?, ?)",
                id, ownerId, name, timezone, storeType, Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    public int updateNameTimezone(String id, String name, String timezone, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE stores SET name = ?, timezone = ?, updated_at = ? WHERE id = ?",
                name, timezone, Timestamp.valueOf(now), id);
    }

    public boolean lockByIdForUpdate(String id) {
        List<String> rows = jdbcTemplate.queryForList(
                "SELECT id FROM stores WHERE id = ? AND deleted_at IS NULL FOR UPDATE", String.class, id);
        return !rows.isEmpty();
    }

    public List<StoreRow> listActiveStoresForUser(String userId, int limit, long offset) {
        return jdbcTemplate.query(
                "SELECT s.id, s.owner_id, s.name, s.timezone, s.status, s.store_type, s.seed_version, "
                        + "s.eval_run_id, s.deleted_at, s.created_at, s.updated_at "
                        + "FROM stores s JOIN store_members m ON m.store_id = s.id "
                        + "WHERE m.user_id = ? AND m.status = 'ACTIVE' AND s.status = 'ACTIVE' "
                        + "AND s.deleted_at IS NULL ORDER BY s.created_at DESC, s.id ASC LIMIT ? OFFSET ?",
                ROW_MAPPER, userId, limit, offset);
    }

    public long countActiveStoresForUser(String userId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM stores s JOIN store_members m ON m.store_id = s.id "
                        + "WHERE m.user_id = ? AND m.status = 'ACTIVE' AND s.status = 'ACTIVE' "
                        + "AND s.deleted_at IS NULL",
                Long.class, userId);
        return count == null ? 0L : count;
    }

    private static LocalDateTime toLocal(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }
}
