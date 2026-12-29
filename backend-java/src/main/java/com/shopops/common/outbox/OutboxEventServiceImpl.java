package com.shopops.common.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.trace.TraceContext;
import com.shopops.common.trace.TraceContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@Service
public class OutboxEventServiceImpl implements OutboxEventService {
    private final OutboxEventMapper outboxEventMapper;
    private final ObjectMapper objectMapper;

    public OutboxEventServiceImpl(OutboxEventMapper outboxEventMapper, ObjectMapper objectMapper) {
        this.outboxEventMapper = outboxEventMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public String append(OutboxEventCommand command) {
        String eventId = (command.eventId() == null || command.eventId().isBlank())
                ? UuidV7.nextString() : command.eventId();
        OutboxEventEntity entity = new OutboxEventEntity();
        entity.setId(UuidV7.nextString());
        entity.setEventId(eventId);
        entity.setEventType(requireText(command.eventType(), "eventType"));
        entity.setStoreId(command.storeId());
        entity.setAggregateType(requireText(command.aggregateType(), "aggregateType"));
        entity.setAggregateId(requireText(command.aggregateId(), "aggregateId"));
        if (command.aggregateVersion() == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Missing required field: aggregateVersion",
                    Map.of("field", "aggregateVersion"));
        }
        entity.setAggregateVersion(command.aggregateVersion());
        String traceId = command.traceId();
        if (traceId == null || traceId.isBlank()) {
            traceId = TraceContextHolder.current().map(TraceContext::traceId).orElse(eventId);
        }
        entity.setTraceId(traceId);
        if (command.payload() == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Missing required field: payload",
                    Map.of("field", "payload"));
        }
        try {
            entity.setPayloadJson(objectMapper.writeValueAsString(command.payload()));
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize outbox payload");
        }
        entity.setStatus("PENDING");
        entity.setRetryCount(0);
        entity.setNextAttemptAt(null);
        entity.setLastError(null);
        entity.setPublishedAt(null);
        outboxEventMapper.insert(entity);
        return eventId;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Missing required field: " + field,
                    Map.of("field", field));
        }
        return value;
    }
}
