package com.shopops.common.audit;

import com.shopops.audit.AuditLogCommand;
import com.shopops.audit.AuditLogService;
import com.shopops.common.id.UuidV7;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * T06 security/store audit helpers built on T02's append-only AuditLogService.
 * Global auth events use the reserved all-zero store_id sentinel (no DDL change).
 * Audit payloads never include passwords, JWTs, refresh tokens, cookies or key material.
 */
@Service
public class SecurityAuditService {
    public static final String GLOBAL_AUDIT_STORE_ID = "00000000-0000-0000-0000-000000000000";
    public static final String SOURCE_AUTH_API = "AUTH_API";
    public static final String SOURCE_STORE_API = "STORE_API";
    public static final String SOURCE_OPS_API = "OPS_API";

    private final AuditLogService auditLogService;

    public SecurityAuditService(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    public String recordGlobal(String action, String actorType, String actorId,
                               String bizType, String bizId, Map<String, Object> before,
                               Map<String, Object> after) {
        return auditLogService.append(new AuditLogCommand(
                GLOBAL_AUDIT_STORE_ID, actorType, actorId, SOURCE_AUTH_API, bizType, bizId,
                action, before, after, null, null, null));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public String recordGlobalIndependent(String action, String actorType, String actorId,
                                          String bizType, String bizId, Map<String, Object> before,
                                          Map<String, Object> after) {
        return auditLogService.append(new AuditLogCommand(
                GLOBAL_AUDIT_STORE_ID, actorType, actorId, SOURCE_AUTH_API, bizType, bizId,
                action, before, after, null, null, null));
    }

    public String recordStore(String storeId, String actorType, String actorId, String source,
                              String bizType, String bizId, String action,
                              Map<String, Object> before, Map<String, Object> after) {
        return auditLogService.append(new AuditLogCommand(
                storeId, actorType, actorId, source, bizType, bizId, action,
                before, after, null, null, null));
    }

    public String recordStoreWithRun(String storeId, String actorType, String actorId,
                                     String source, String bizType, String bizId, String action,
                                     Map<String, Object> before, Map<String, Object> after,
                                     String approvalId, String runId) {
        return auditLogService.append(new AuditLogCommand(
                storeId, actorType, actorId, source, bizType, bizId, action,
                before, after, approvalId, runId, null));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public String recordStoreIndependent(String storeId, String actorType, String actorId, String source,
                                         String bizType, String bizId, String action,
                                         Map<String, Object> before, Map<String, Object> after) {
        return auditLogService.append(new AuditLogCommand(
                storeId, actorType, actorId, source, bizType, bizId, action,
                before, after, null, null, null));
    }

    public String recordLoginFailed(String maskedUsername, String reason) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("reason", reason);
        after.put("username_masked", maskedUsername);
        return auditLogService.append(new AuditLogCommand(
                GLOBAL_AUDIT_STORE_ID, "ANONYMOUS", null, SOURCE_AUTH_API, "AUTH",
                UuidV7.nextString(), "AUTH_LOGIN_FAILED", null, after, null, null, null));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public String recordRefreshDenied(String reason, String sessionId) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("reason", reason);
        return auditLogService.append(new AuditLogCommand(
                GLOBAL_AUDIT_STORE_ID, "ANONYMOUS", null, SOURCE_AUTH_API, "AUTH",
                sessionId == null ? UuidV7.nextString() : sessionId,
                "AUTH_REFRESH_DENIED", null, after, null, null, null));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public String recordAccessDenied(String storeId, String userId, String source,
                                     String action, String reason, String path) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("reason", reason);
        if (path != null) {
            String safePath = path.length() > 256 ? path.substring(0, 256) : path;
            after.put("path", safePath);
        }
        String safeStoreId = (storeId == null || storeId.length() != 36) ? GLOBAL_AUDIT_STORE_ID : storeId;
        return auditLogService.append(new AuditLogCommand(
                safeStoreId, userId == null ? "ANONYMOUS" : "USER", userId, source,
                "STORE_ACCESS", safeStoreId, action, null, after, null, null, null));
    }

    public static String maskUsername(String username) {
        if (username == null || username.isBlank()) {
            return "***";
        }
        String trimmed = username.trim();
        if (trimmed.length() <= 2) {
            return "***";
        }
        return trimmed.substring(0, 2) + "***";
    }
}
