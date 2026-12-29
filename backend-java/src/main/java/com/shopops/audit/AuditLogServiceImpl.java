package com.shopops.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.audit.entity.AuditLogEntity;
import com.shopops.audit.mapper.AuditLogMapper;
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
public class AuditLogServiceImpl implements AuditLogService {
    private final AuditLogMapper auditLogMapper;
    private final ObjectMapper objectMapper;

    public AuditLogServiceImpl(AuditLogMapper auditLogMapper, ObjectMapper objectMapper) {
        this.auditLogMapper = auditLogMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public String append(AuditLogCommand command) {
        AuditLogEntity entity = new AuditLogEntity();
        entity.setId(UuidV7.nextString());
        entity.setStoreId(requireText(command.storeId(), "storeId"));
        entity.setActorType(requireText(command.actorType(), "actorType"));
        entity.setActorId(command.actorId());
        entity.setSource(requireText(command.source(), "source"));
        entity.setBizType(requireText(command.bizType(), "bizType"));
        entity.setBizId(requireText(command.bizId(), "bizId"));
        entity.setAction(requireText(command.action(), "action"));
        entity.setBeforeJson(toJson(command.before()));
        entity.setAfterJson(toJson(command.after()));
        entity.setApprovalId(command.approvalId());
        entity.setRunId(command.runId());
        String traceId = command.traceId();
        if (traceId == null || traceId.isBlank()) {
            traceId = TraceContextHolder.current().map(TraceContext::traceId)
                    .orElseGet(() -> TraceContext.generate().traceId());
        }
        entity.setTraceId(traceId);
        auditLogMapper.insert(entity);
        return entity.getId();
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
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize audit payload");
        }
    }
}
