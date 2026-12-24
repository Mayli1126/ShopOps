package com.shopops.audit;

/**
 * Append-only audit writer. Intentional absence of update/delete methods (implementation doc §11.4).
 */
public interface AuditLogService {
    String append(AuditLogCommand command);
}
