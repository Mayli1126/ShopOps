package com.shopops.common.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

/**
 * Generic HTTP idempotency coordinator shared by approval proposal/decision APIs. Mirrors T08
 * order behavior: claim is committed before the business transaction, completion can be committed
 * with the business transaction, failure marks the row FAILED so the same key+hash may retry.
 */
@Service
public class HttpIdempotencyCoordinator {
    private static final Logger log = LoggerFactory.getLogger(HttpIdempotencyCoordinator.class);
    private static final int TTL_HOURS = 24;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public HttpIdempotencyCoordinator(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public Claim claim(String storeId, String scope, String key, String requestHash,
                       String resourceType) {
        validate(scope, key, requestHash);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime expiresAt = now.plusHours(TTL_HOURS);
        try {
            jdbcTemplate.update(
                    "INSERT INTO idempotency_records (id, store_id, scope, `key`, request_hash, "
                            + "status, resource_type, expires_at, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, 'IN_PROGRESS', ?, ?, ?, ?)",
                    UuidV7.nextString(), storeId, scope, key, requestHash, resourceType,
                    Timestamp.valueOf(expiresAt), Timestamp.valueOf(now), Timestamp.valueOf(now));
            return new Claim(false, null, null);
        } catch (DataIntegrityViolationException duplicate) {
            return resolveExisting(storeId, scope, key, requestHash, resourceType, now, expiresAt);
        }
    }

    private Claim resolveExisting(String storeId, String scope, String key, String requestHash,
                                  String resourceType, LocalDateTime now, LocalDateTime expiresAt) {
        Record record = find(scope, key);
        if (record == null) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Idempotency record disappeared");
        }
        if (!record.expiresAt().isAfter(now)) {
            int reclaimed = jdbcTemplate.update(
                    "UPDATE idempotency_records SET store_id = ?, request_hash = ?, status = 'IN_PROGRESS', "
                            + "response_status = NULL, response_body_json = NULL, resource_type = ?, "
                            + "resource_id = NULL, expires_at = ?, updated_at = ? "
                            + "WHERE scope = ? AND `key` = ? AND expires_at <= ?",
                    storeId, requestHash, resourceType, Timestamp.valueOf(expiresAt),
                    Timestamp.valueOf(now), scope, key, Timestamp.valueOf(now));
            if (reclaimed == 1) {
                return new Claim(false, null, null);
            }
            record = find(scope, key);
            if (record == null) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR, "Idempotency record disappeared");
            }
        }
        if (!record.requestHash().equals(requestHash)) {
            throw new ApiException(ErrorCode.IDEMPOTENCY_CONFLICT, "Idempotency-Key 已用于不同请求",
                    Map.of("field", "Idempotency-Key"));
        }
        if ("COMPLETED".equals(record.status())) {
            return new Claim(true, record.responseStatus(), record.responseBodyJson());
        }
        if ("FAILED".equals(record.status())) {
            int retried = jdbcTemplate.update(
                    "UPDATE idempotency_records SET status = 'IN_PROGRESS', response_status = NULL, "
                            + "response_body_json = NULL, resource_type = ?, resource_id = NULL, "
                            + "expires_at = ?, updated_at = ? "
                            + "WHERE scope = ? AND `key` = ? AND status = 'FAILED' AND request_hash = ?",
                    resourceType, Timestamp.valueOf(expiresAt), Timestamp.valueOf(now),
                    scope, key, requestHash);
            if (retried == 1) {
                return new Claim(false, null, null);
            }
            record = find(scope, key);
            if (record != null && "COMPLETED".equals(record.status())) {
                return new Claim(true, record.responseStatus(), record.responseBodyJson());
            }
        }
        throw new ApiException(ErrorCode.REQUEST_IN_PROGRESS, "相同 Idempotency-Key 请求正在处理中",
                Map.of("retry_after_seconds", 1));
    }

    public void completeInTransaction(String scope, String key, int responseStatus, Object responseBody,
                                      String resourceType, String resourceId) {
        complete(scope, key, responseStatus, responseBody, resourceType, resourceId);
    }

    public void complete(String scope, String key, int responseStatus, Object responseBody,
                         String resourceType, String resourceId) {
        String bodyJson = toJson(responseBody);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        int updated = jdbcTemplate.update(
                "UPDATE idempotency_records SET status = 'COMPLETED', response_status = ?, "
                        + "response_body_json = ?, resource_type = ?, resource_id = ?, updated_at = ? "
                        + "WHERE scope = ? AND `key` = ? AND status = 'IN_PROGRESS'",
                responseStatus, bodyJson, resourceType, resourceId, Timestamp.valueOf(now), scope, key);
        if (updated != 1) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to complete idempotency record");
        }
    }

    public void fail(String scope, String key) {
        try {
            jdbcTemplate.update(
                    "UPDATE idempotency_records SET status = 'FAILED', updated_at = ? "
                            + "WHERE scope = ? AND `key` = ? AND status = 'IN_PROGRESS'",
                    Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC)), scope, key);
        } catch (RuntimeException ex) {
            log.warn("Failed to mark idempotency record FAILED; it will expire after TTL");
        }
    }

    private Record find(String scope, String key) {
        List<Record> rows = jdbcTemplate.query(
                "SELECT request_hash, status, response_status, response_body_json, expires_at "
                        + "FROM idempotency_records WHERE scope = ? AND `key` = ?",
                (rs, rowNum) -> new Record(
                        rs.getString("request_hash"),
                        rs.getString("status"),
                        rs.getObject("response_status") == null ? null : rs.getInt("response_status"),
                        rs.getString("response_body_json"),
                        rs.getTimestamp("expires_at").toLocalDateTime()),
                scope, key);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize idempotency response");
        }
    }

    private static void validate(String scope, String key, String requestHash) {
        if (scope == null || scope.isBlank() || scope.length() > 128) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Invalid idempotency scope");
        }
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 长度须为 8-128",
                    Map.of("field", "Idempotency-Key"));
        }
        if (requestHash == null || requestHash.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Missing request hash");
        }
    }

    public record Claim(boolean replay, Integer responseStatus, String responseBodyJson) {
    }

    private record Record(String requestHash, String status, Integer responseStatus,
                          String responseBodyJson, LocalDateTime expiresAt) {
    }
}
