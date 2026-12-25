package com.shopops.approval.service;

import com.shopops.approval.repository.ApprovalRepository;
import com.shopops.approval.repository.ApprovalRows.ApprovalRow;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Approval lifecycle transitions without argument validation. Callers must hold the approval row
 * lock inside a transaction; expiry transitions always commit independently before errors are
 * surfaced to callers (D21 Q6).
 */
@Service
public class ApprovalLifecycleService {
    private static final Logger log = LoggerFactory.getLogger(ApprovalLifecycleService.class);

    private final ApprovalRepository approvalRepository;
    private final ApprovalEventService eventService;
    private final ActionHandlerRegistry handlerRegistry;
    private final ApprovalViewMapper viewMapper;

    public ApprovalLifecycleService(ApprovalRepository approvalRepository,
                                    ApprovalEventService eventService,
                                    ActionHandlerRegistry handlerRegistry,
                                    ApprovalViewMapper viewMapper) {
        this.approvalRepository = approvalRepository;
        this.eventService = eventService;
        this.handlerRegistry = handlerRegistry;
        this.viewMapper = viewMapper;
    }

    /**
     * Must be called with the locked row inside an active transaction. Commits through the caller's
     * transaction; callers that were triggered by an error path return after commit and only then
     * throw APPROVAL_EXPIRED.
     */
    public ApprovalRow expireLocked(ApprovalRow row, LocalDateTime now, String source) {
        int updated = approvalRepository.markExpired(row.id(), row.version(), now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "审批状态已变化");
        }
        eventService.appendEvent(row.storeId(), row.id(), "EXPIRED", null, "审批过期", now);
        Map<String, Object> after = eventService.auditSnapshot(row, "EXPIRED", null);
        after.put("expires_at", ApprovalEventService.instant(row.expiresAt()));
        eventService.appendAudit(row.storeId(), row.id(), row.agentRunId(), "SYSTEM", null,
                source, "APPROVAL_EXPIRED", Map.of("status", row.status()), after);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approval_id", row.id());
        payload.put("action_type", row.actionType());
        payload.put("expires_at", ApprovalEventService.instant(row.expiresAt()));
        eventService.appendOutbox("approval.expired", row.storeId(), row.id(),
                row.version() + 1, payload);
        try {
            notifyDecision(row, "EXPIRED", null, "审批过期", now);
        } catch (RuntimeException ex) {
            // Expiry must still commit independently before APPROVAL_EXPIRED is surfaced (D21 Q6).
            log.warn("Pending object expiry writeback failed for approval {}: {}",
                    row.id(), ex.getClass().getSimpleName());
        }
        return approvalRepository.findById(row.id()).orElse(row);
    }

    public void notifyDecision(ApprovalRow row, String decisionStatus, String actorUserId,
                               String comment, LocalDateTime now) {
        Optional<ActionHandler> handler = handlerRegistry.find(row.actionType());
        if (handler.isEmpty()) {
            return;
        }
        ActionDecisionContext context = new ActionDecisionContext(
                row.storeId(), row.id(), row.actionType(), row.approvalMode(), actorUserId,
                row.requesterUserId(), row.bizType(), row.bizId(), row.expectedBizVersion(),
                viewMapper.readJson(row.paramsJson()), decisionStatus, comment, now);
        handler.get().onDecision(context);
    }
}
