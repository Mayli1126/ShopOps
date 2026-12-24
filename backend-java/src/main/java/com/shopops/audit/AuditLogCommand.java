package com.shopops.audit;

/**
 * Command for appending one append-only audit_logs row.
 */
public record AuditLogCommand(
        String storeId,
        String actorType,
        String actorId,
        String source,
        String bizType,
        String bizId,
        String action,
        Object before,
        Object after,
        String approvalId,
        String runId,
        String traceId) {
}
