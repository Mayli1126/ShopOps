package com.shopops.common.idempotency;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;

@Service
public class IdempotencyRecordServiceImpl implements IdempotencyRecordService {
    public static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_FAILED = "FAILED";
    private static final long DEFAULT_TTL_HOURS = 24L;

    private final IdempotencyRecordMapper idempotencyRecordMapper;
    private final ObjectMapper objectMapper;

    public IdempotencyRecordServiceImpl(IdempotencyRecordMapper idempotencyRecordMapper,
                                        ObjectMapper objectMapper) {
        this.idempotencyRecordMapper = idempotencyRecordMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    public Optional<IdempotencyRecordEntity> find(String scope, String key) {
        requireText(scope, "scope");
        requireText(key, "key");
        return Optional.ofNullable(idempotencyRecordMapper.selectOne(
                new LambdaQueryWrapper<IdempotencyRecordEntity>()
                        .eq(IdempotencyRecordEntity::getScope, scope)
                        .eq(IdempotencyRecordEntity::getKey, key)));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public IdempotencyRecordEntity begin(IdempotencyBeginCommand command) {
        String scope = requireText(command.scope(), "scope");
        String key = requireText(command.key(), "key");
        String requestHash = requireText(command.requestHash(), "requestHash");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime expiresAt = command.expiresAt() != null
                ? command.expiresAt() : now.plusHours(DEFAULT_TTL_HOURS);

        IdempotencyRecordEntity entity = new IdempotencyRecordEntity();
        entity.setId(UuidV7.nextString());
        entity.setStoreId(command.storeId());
        entity.setScope(scope);
        entity.setKey(key);
        entity.setRequestHash(requestHash);
        entity.setStatus(STATUS_IN_PROGRESS);
        entity.setResourceType(command.resourceType());
        entity.setResourceId(command.resourceId());
        entity.setExpiresAt(expiresAt);
        idempotencyRecordMapper.insert(entity);
        return entity;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void complete(String scope, String key, int responseStatus, Object responseBody,
                         String resourceType, String resourceId) {
        requireText(scope, "scope");
        requireText(key, "key");
        String bodyJson = toJson(responseBody);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        idempotencyRecordMapper.update(null,
                new LambdaUpdateWrapper<IdempotencyRecordEntity>()
                        .eq(IdempotencyRecordEntity::getScope, scope)
                        .eq(IdempotencyRecordEntity::getKey, key)
                        .set(IdempotencyRecordEntity::getStatus, STATUS_COMPLETED)
                        .set(IdempotencyRecordEntity::getResponseStatus, responseStatus)
                        .set(IdempotencyRecordEntity::getResponseBodyJson, bodyJson)
                        .set(IdempotencyRecordEntity::getResourceType, resourceType)
                        .set(IdempotencyRecordEntity::getResourceId, resourceId)
                        .set(IdempotencyRecordEntity::getUpdatedAt, now));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void fail(String scope, String key) {
        requireText(scope, "scope");
        requireText(key, "key");
        idempotencyRecordMapper.update(null,
                new LambdaUpdateWrapper<IdempotencyRecordEntity>()
                        .eq(IdempotencyRecordEntity::getScope, scope)
                        .eq(IdempotencyRecordEntity::getKey, key)
                        .set(IdempotencyRecordEntity::getStatus, STATUS_FAILED)
                        .set(IdempotencyRecordEntity::getUpdatedAt, LocalDateTime.now(ZoneOffset.UTC)));
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Missing required field: " + field,
                    Map.of("field", field));
        }
        return value;
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize idempotency response");
        }
    }
}
