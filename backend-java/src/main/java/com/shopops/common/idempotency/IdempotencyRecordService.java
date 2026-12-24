package com.shopops.common.idempotency;

import java.util.Optional;

/**
 * Low-level idempotency_records storage skeleton. HTTP idempotency interception and full business
 * idempotency are wired by later tasks (T11/T28).
 */
public interface IdempotencyRecordService {
    Optional<IdempotencyRecordEntity> find(String scope, String key);

    IdempotencyRecordEntity begin(IdempotencyBeginCommand command);

    void complete(String scope, String key, int responseStatus, Object responseBody,
                  String resourceType, String resourceId);

    void fail(String scope, String key);
}
