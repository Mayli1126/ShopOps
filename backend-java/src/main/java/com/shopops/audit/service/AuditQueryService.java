package com.shopops.audit.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.service.ApprovalSanitizer;
import com.shopops.audit.dto.AuditLogResponse;
import com.shopops.audit.repository.AuditQueryRepository;
import com.shopops.audit.repository.AuditQueryRepository.AuditRow;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** T17 audit log query with store isolation and response masking. */
@Service
public class AuditQueryService {
    private final AuditQueryRepository auditRepository;
    private final OpsSupport support;
    private final ApprovalSanitizer sanitizer;
    private final ObjectMapper objectMapper;

    public AuditQueryService(AuditQueryRepository auditRepository, OpsSupport support,
                             ApprovalSanitizer sanitizer, ObjectMapper objectMapper) {
        this.auditRepository = auditRepository;
        this.support = support;
        this.sanitizer = sanitizer;
        this.objectMapper = objectMapper;
    }

    public PageResult<AuditLogResponse> list(String userId, String storeId, String bizTypeRaw,
                                             String bizIdRaw, String actionRaw,
                                             String actorTypeRaw, String actorIdRaw,
                                             String traceIdRaw, String fromRaw, String toRaw,
                                             Integer page, Integer pageSize, String sort) {
        support.requireRead(userId, storeId);
        String bizType = normalizeText(bizTypeRaw);
        String bizId = OpsSupport.optionalUuid(bizIdRaw, "biz_id");
        String action = normalizeText(actionRaw);
        String actorType = normalizeText(actorTypeRaw);
        String actorId = OpsSupport.optionalUuid(actorIdRaw, "actor_id");
        String traceId = normalizeText(traceIdRaw);
        LocalDateTime from = fromRaw == null || fromRaw.isBlank() ? null
                : OpsSupport.parseDateTime(fromRaw, "from");
        LocalDateTime to = toRaw == null || toRaw.isBlank() ? null
                : OpsSupport.parseDateTime(toRaw, "to");
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "from 不能晚于 to",
                    Map.of("field", "from"));
        }
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        String sortValue = OpsSupport.validateSort(sort);
        long total = auditRepository.count(storeId, bizType, bizId, action, actorType, actorId,
                traceId, from, to);
        List<AuditLogResponse> items = auditRepository
                .list(storeId, bizType, bizId, action, actorType, actorId, traceId, from, to,
                        sortValue, query.pageSize(), query.offset()).stream()
                .map(this::toResponse)
                .toList();
        return PageResult.of(items, total, query);
    }

    private AuditLogResponse toResponse(AuditRow row) {
        return new AuditLogResponse(row.id(), row.storeId(), row.actorType(), row.actorId(),
                row.source(), row.bizType(), row.bizId(), row.action(),
                sanitizeJson(row.beforeJson()), sanitizeJson(row.afterJson()), row.approvalId(),
                row.runId(), row.traceId(), row.createdAt());
    }

    private JsonNode sanitizeJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (node == null || node.isNull()) {
                return null;
            }
            JsonNode masked = sanitizer.sanitizeJson(node);
            return sanitizeTextNodes(masked);
        } catch (Exception ex) {
            return null;
        }
    }

    private JsonNode sanitizeTextNodes(JsonNode node) {
        if (node == null || node.isNull()) {
            return node;
        }
        if (node.isObject()) {
            ObjectNode copy = objectMapper.createObjectNode();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                copy.set(entry.getKey(), sanitizeTextNodes(entry.getValue()));
            }
            return copy;
        }
        if (node.isArray()) {
            ArrayNode copy = objectMapper.createArrayNode();
            for (JsonNode item : node) {
                copy.add(sanitizeTextNodes(item));
            }
            return copy;
        }
        if (node.isTextual()) {
            return objectMapper.getNodeFactory().textNode(
                    sanitizer.sanitizeText(node.asText(), 4000));
        }
        return node.deepCopy();
    }

    private static String normalizeText(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
