package com.shopops.approval.service;

import com.shopops.approval.repository.ApprovalRows.ApprovalRow;
import com.shopops.approval.repository.ApprovalRepository;
import com.shopops.audit.AuditLogCommand;
import com.shopops.audit.AuditLogService;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Approval event/audit/outbox append helper. All methods require a caller-owned transaction when
 * the write must be atomic with approval state mutation; phase-2 calls run in its independent tx.
 */
@Service
public class ApprovalEventService {
    public static final String SOURCE_OPS_API = "OPS_API";
    public static final String SOURCE_WORKER = "APPROVAL_WORKER";
    public static final String AGGREGATE_TYPE = "APPROVAL";

    private static final DateTimeFormatter ISO_INSTANT = DateTimeFormatter.ISO_INSTANT;

    private final ApprovalRepository approvalRepository;
    private final AuditLogService auditLogService;
    private final OutboxEventService outboxEventService;
    private final ApprovalSanitizer sanitizer;

    public ApprovalEventService(ApprovalRepository approvalRepository,
                                AuditLogService auditLogService,
                                OutboxEventService outboxEventService,
                                ApprovalSanitizer sanitizer) {
        this.approvalRepository = approvalRepository;
        this.auditLogService = auditLogService;
        this.outboxEventService = outboxEventService;
        this.sanitizer = sanitizer;
    }

    public void appendEvent(String storeId, String approvalId, String eventType, String actorId,
                            String comment, LocalDateTime now) {
        approvalRepository.insertEvent(storeId, approvalId, eventType, actorId,
                sanitizer.sanitizeText(comment), now);
    }

    public String appendOutbox(String eventType, String storeId, String approvalId,
                               long aggregateVersion, Object payload) {
        return outboxEventService.append(new OutboxEventCommand(
                UuidV7.nextString(), eventType, storeId, AGGREGATE_TYPE, approvalId,
                aggregateVersion, payload, null));
    }

    public void appendAudit(String storeId, String approvalId, String runId, String actorType,
                            String actorId, String source, String action, Map<String, Object> before,
                            Map<String, Object> after) {
        auditLogService.append(new AuditLogCommand(storeId, actorType, actorId, source,
                "APPROVAL", approvalId, action, before, after, approvalId, runId, null));
    }

    public Map<String, Object> auditSnapshot(ApprovalRow row, String status, String comment) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("approval_id", row.id());
        after.put("status", status);
        after.put("approval_mode", row.approvalMode());
        after.put("action_type", row.actionType());
        after.put("biz_type", row.bizType());
        after.put("biz_id", row.bizId());
        after.put("expected_biz_version", row.expectedBizVersion());
        after.put("risk_level", row.riskLevel());
        after.put("requester_user_id", row.requesterUserId());
        if (row.agentRunId() != null) {
            after.put("agent_run_id", row.agentRunId());
        }
        after.put("execution_attempts", row.executionAttempts());
        after.put("expires_at", instant(row.expiresAt()));
        if (comment != null) {
            after.put("comment", sanitizer.sanitizeText(comment));
        }
        if (row.executionErrorType() != null) {
            after.put("execution_error_type", row.executionErrorType());
            after.put("execution_error_message", sanitizer.sanitizeError(row.executionErrorMessage()));
        }
        return after;
    }

    public static String instant(LocalDateTime value) {
        return value == null ? null : ISO_INSTANT.format(value.toInstant(ZoneOffset.UTC));
    }
}
