package com.shopops.order.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Serializes per-user cart/address mutations via a row lock on users. */
@Repository
public class UserLockRepository {
    private final JdbcTemplate jdbcTemplate;

    public UserLockRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void lockUser(String userId) {
        jdbcTemplate.queryForList("SELECT id FROM users WHERE id = ? FOR UPDATE", String.class, userId);
    }
}
