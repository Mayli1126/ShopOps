package com.shopops.auth.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public class AuthSessionRepository {
    private static final RowMapper<AuthSessionRow> ROW_MAPPER = (rs, rowNum) -> new AuthSessionRow(
            rs.getString("id"),
            rs.getString("user_id"),
            rs.getString("refresh_token_hash"),
            toLocal(rs.getTimestamp("expires_at")),
            toLocal(rs.getTimestamp("revoked_at")),
            toLocal(rs.getTimestamp("last_used_at")),
            rs.getString("user_agent"),
            rs.getString("ip"),
            toLocal(rs.getTimestamp("created_at")),
            toLocal(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public AuthSessionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(String id, String userId, String refreshTokenHash, LocalDateTime expiresAt,
                       String userAgent, String ip, LocalDateTime now) {
        jdbcTemplate.update(
                "INSERT INTO auth_sessions (id, user_id, refresh_token_hash, expires_at, "
                        + "user_agent, ip, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                id, userId, refreshTokenHash, Timestamp.valueOf(expiresAt),
                userAgent, ip, Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    public Optional<AuthSessionRow> findByHash(String refreshTokenHash) {
        return jdbcTemplate.query(
                        "SELECT id, user_id, refresh_token_hash, expires_at, revoked_at, last_used_at, "
                                + "user_agent, ip, created_at, updated_at FROM auth_sessions "
                                + "WHERE refresh_token_hash = ?",
                        ROW_MAPPER, refreshTokenHash)
                .stream().findFirst();
    }

    /**
     * Atomically rotates a session: only a non-revoked, non-expired row can be revoked once.
     * Returns 1 for the winner of concurrent refreshes, 0 otherwise.
     */
    public int revokeActiveByHash(String refreshTokenHash, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE auth_sessions SET revoked_at = ?, last_used_at = ?, updated_at = ? "
                        + "WHERE refresh_token_hash = ? AND revoked_at IS NULL AND expires_at > ?",
                Timestamp.valueOf(now), Timestamp.valueOf(now), Timestamp.valueOf(now),
                refreshTokenHash, Timestamp.valueOf(now));
    }

    public int revokeActiveByIdForUser(String id, String userId, LocalDateTime now) {
        return jdbcTemplate.update(
                "UPDATE auth_sessions SET revoked_at = ?, last_used_at = ?, updated_at = ? "
                        + "WHERE id = ? AND user_id = ? AND revoked_at IS NULL",
                Timestamp.valueOf(now), Timestamp.valueOf(now), Timestamp.valueOf(now), id, userId);
    }

    private static LocalDateTime toLocal(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }
}
