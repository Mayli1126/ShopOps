package com.shopops.simulator.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class StoreConfigRepository {
    private static final String COLUMNS =
            "id, store_id, config_type, config_json, version, updated_by, created_at, updated_at";
    private static final RowMapper<StoreConfigRow> MAPPER = (rs, rowNum) -> new StoreConfigRow(
            rs.getString("id"), rs.getString("store_id"), rs.getString("config_type"),
            rs.getString("config_json"), rs.getLong("version"), rs.getString("updated_by"),
            local(rs.getTimestamp("created_at")), local(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public StoreConfigRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<StoreConfigRow> find(String storeId, String configType) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM store_configs WHERE store_id = ? AND config_type = ?",
                MAPPER, storeId, configType).stream().findFirst();
    }

    public Optional<StoreConfigRow> findForUpdate(String storeId, String configType) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM store_configs WHERE store_id = ? AND config_type = ? "
                        + "FOR UPDATE", MAPPER, storeId, configType).stream().findFirst();
    }

    public long count(String storeId) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM store_configs WHERE store_id = ?", Long.class, storeId);
        return value == null ? 0L : value;
    }

    public List<StoreConfigRow> list(String storeId, String sort, int limit, long offset) {
        String order = "created_at".equals(sort)
                ? "ORDER BY created_at ASC, id ASC" : "ORDER BY created_at DESC, id ASC";
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM store_configs WHERE store_id = ? " + order
                        + " LIMIT ? OFFSET ?", MAPPER, storeId, limit, offset);
    }

    public void insert(StoreConfigRow row) {
        jdbcTemplate.update(
                "INSERT INTO store_configs (id, store_id, config_type, config_json, version, "
                        + "updated_by, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.storeId(), row.configType(), row.configJson(), row.version(),
                row.updatedBy(), ts(row.createdAt()), ts(row.updatedAt()));
    }

    public int update(String id, long expectedVersion, String configJson, String updatedBy,
                      LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE store_configs SET config_json = ?, version = version + 1, updated_by = ?, "
                        + "updated_at = ? WHERE id = ? AND version = ?",
                configJson, updatedBy, ts(now), id, expectedVersion);
    }

    private static Timestamp ts(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static LocalDateTime local(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    public record StoreConfigRow(String id, String storeId, String configType, String configJson,
                                 long version, String updatedBy, LocalDateTime createdAt,
                                 LocalDateTime updatedAt) {
    }
}
