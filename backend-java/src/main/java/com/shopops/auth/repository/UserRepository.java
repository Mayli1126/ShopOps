package com.shopops.auth.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public class UserRepository {
    private static final RowMapper<UserRow> ROW_MAPPER = (rs, rowNum) -> new UserRow(
            rs.getString("id"),
            rs.getString("username"),
            rs.getString("password_hash"),
            rs.getString("nickname"),
            rs.getString("status"),
            rs.getString("platform_role"),
            toLocal(rs.getTimestamp("deleted_at")),
            toLocal(rs.getTimestamp("created_at")),
            toLocal(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public UserRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<UserRow> findById(String id) {
        return jdbcTemplate.query(
                        "SELECT id, username, password_hash, nickname, status, platform_role, "
                                + "deleted_at, created_at, updated_at FROM users WHERE id = ?",
                        ROW_MAPPER, id)
                .stream().findFirst();
    }

    public Optional<UserRow> findByUsername(String username) {
        return jdbcTemplate.query(
                        "SELECT id, username, password_hash, nickname, status, platform_role, "
                                + "deleted_at, created_at, updated_at FROM users WHERE username = ?",
                        ROW_MAPPER, username)
                .stream().findFirst();
    }

    public void insert(String id, String username, String passwordHash, String nickname,
                       LocalDateTime now) {
        jdbcTemplate.update(
                "INSERT INTO users (id, username, password_hash, nickname, status, platform_role, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, 'ACTIVE', 'NONE', ?, ?)",
                id, username, passwordHash, nickname, Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    private static LocalDateTime toLocal(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }
}
