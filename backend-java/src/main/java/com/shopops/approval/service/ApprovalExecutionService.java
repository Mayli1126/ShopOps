package com.shopops.approval.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.approval.repository.ApprovalRepository;
import com.shopops.approval.repository.ApprovalRows.ApprovalEventRow;
import com.shopops.approval.repository.ApprovalRows.ApprovalRow;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionFailedContext;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.trace.TraceContextScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T11 two-phase approval execution. Phase 1 is one business transaction (handler domain effects +
 * approval EXECUTED + events/audit/outbox); any failure rolls it back completely. Phase 2 runs in
 * an independent REQUIRES_NEW transaction to record retry/terminal failure and pending writeback.
 */
@Service
public class ApprovalExecutionService {
    private static final Logger log = LoggerFactory.getLogger(ApprovalExecutionService.class);

    private final ApprovalRepository approvalRepository;
    private final ApprovalViewMapper viewMapper;
    private final ApprovalLifecycleService lifecycleService;
    private final ApprovalEventService eventService;
    private final ApprovalConfigService configService;
    private final ActionHandlerRegistry handlerRegistry;
    private final ApprovalParamsHasher paramsHasher;
    private final ApprovalSanitizer sanitizer;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate phase1Template;
    private final TransactionTemplate phase2Template;
    private final int batchSize;

    public ApprovalExecutionService(ApprovalRepository approvalRepository,
                                    ApprovalViewMapper viewMapper,
                                    ApprovalLifecycleService lifecycleService,
                                    ApprovalEventService eventService,
                                    ApprovalConfigService configService,
                                    ActionHandlerRegistry handlerRegistry,
                                    ApprovalParamsHasher paramsHasher,
                                    ApprovalSanitizer sanitizer,
                                    ObjectMapper objectMapper,
                                    PlatformTransactionManager transactionManager,
                                    @Value("${shopops.approval.execution-scan-batch-size:100}")
                                    int batchSize) {
        this.approvalRepository = approvalRepository;
        this.viewMapper = viewMapper;
        this.lifecycleService = lifecycleService;
        this.eventService = eventService;
        this.configService = configService;
        this.handlerRegistry = handlerRegistry;
        this.paramsHasher = paramsHasher;
        this.sanitizer = sanitizer;
        this.objectMapper = objectMapper;
        this.phase1Template = new TransactionTemplate(transactionManager);
        this.phase2Template = new TransactionTemplate(transactionManager);
        this.phase2Template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.batchSize = Math.max(1, batchSize);
    }

    public DispatchResult dispatch(String approvalId, LocalDateTime now) {
        try (TraceContextScope ignored = TraceContextScope.ensure("approval-execution")) {
            Phase1Outcome outcome;
            try {
                outcome = phase1Template.execute(tx -> executePhase1InTx(approvalId, now));
            } catch (RuntimeException ex) {
                ActionExecutionException failure = classify(ex);
                recordFailureIndependently(approvalId, failure, now);
                return new DispatchResult(true, false, true);
            }
            if (outcome == null) {
                return new DispatchResult(false, false, false);
            }
            if (outcome == Phase1Outcome.EXECUTED) {
                return new DispatchResult(true, true, false);
            }
            if (outcome == Phase1Outcome.EXPIRED) {
                expireApprovedIndependently(approvalId, now);
                return new DispatchResult(true, false, false);
            }
            return new DispatchResult(false, false, false);
        }
    }

    private Phase1Outcome executePhase1InTx(String approvalId, LocalDateTime now) {
        ApprovalRow row = approvalRepository.findByIdForUpdate(approvalId).orElse(null);
        if (row == null || !"APPROVED".equals(row.status())) {
            return Phase1Outcome.NOOP;
        }
        if (!row.expiresAt().isAfter(now)) {
            return Phase1Outcome.EXPIRED;
        }
        String paramsHash = paramsHasher.hash(viewMapper.readJson(row.paramsJson()));
        if (!paramsHash.equals(row.paramsHash())) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "审批参数哈希不一致");
        }
        ActionHandler handler = handlerRegistry.find(row.actionType())
                .orElseThrow(() -> new ActionExecutionException("APPROVAL_EXECUTION_FAILED", false,
                        "执行器不可用"));
        JsonNode params = viewMapper.readJson(row.paramsJson());
        ActionExecutionResult executionResult = handler.execute(new ActionExecutionContext(
                row.storeId(), row.id(), row.actionType(), row.approvalMode(), row.bizType(),
                row.bizId(), row.requesterUserId(), row.decidedBy(), row.expectedBizVersion(),
                row.executionAttempts() + 1, params, now));
        JsonNode resultNode = executionResult == null ? null : executionResult.result();
        if (resultNode != null && !resultNode.isNull() && !resultNode.isObject()) {
            throw new ActionExecutionException("APPROVAL_EXECUTION_FAILED", false,
                    "执行结果必须为 JSON 对象");
        }
        String resultJson = resultNode == null || resultNode.isNull() ? null : toJson(resultNode);
        int updated = approvalRepository.markExecuted(row.id(), row.version(), now, resultJson);
        if (updated != 1) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "审批状态并发冲突");
        }
        eventService.appendEvent(row.storeId(), row.id(), "EXECUTED", null, "执行成功", now);
        Map<String, Object> after = eventService.auditSnapshot(row, "EXECUTED", null);
        after.put("executed_at", ApprovalEventService.instant(now));
        eventService.appendAudit(row.storeId(), row.id(), row.agentRunId(), "SYSTEM", null,
                ApprovalEventService.SOURCE_WORKER, "APPROVAL_EXECUTED",
                Map.of("status", "APPROVED"), after);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approval_id", row.id());
        payload.put("action_type", row.actionType());
        payload.put("biz_type", row.bizType());
        payload.put("biz_id", row.bizId());
        eventService.appendOutbox("approval.executed", row.storeId(), row.id(),
                row.version() + 1, payload);
        return Phase1Outcome.EXECUTED;
    }

    private void expireApprovedIndependently(String approvalId, LocalDateTime now) {
        try {
            phase2Template.execute(tx -> {
                ApprovalRow row = approvalRepository.findByIdForUpdate(approvalId).orElse(null);
                if (row == null || !"APPROVED".equals(row.status())) {
                    return null;
                }
                if (!row.expiresAt().isAfter(now)) {
                    lifecycleService.expireLocked(row, now, ApprovalEventService.SOURCE_WORKER);
                }
                return null;
            });
        } catch (RuntimeException ex) {
            log.warn("Phase-2 expiry failed for approval {}: {}", approvalId,
                    ex.getClass().getSimpleName());
        }
    }

    private void recordFailureIndependently(String approvalId, ActionExecutionException failure,
                                            LocalDateTime now) {
        String errorType = ApprovalSanitizer.truncate(failure.getErrorType(), 64);
        String errorMessage = sanitizer.sanitizeError(failure.safeMessage());
        try {
            phase2Template.execute(tx -> recordFailureInTx(approvalId, errorType,
                    failure.isRetryable(), errorMessage, now));
        } catch (RuntimeException ex) {
            log.warn("Phase-2 failure recording failed for approval {}: {}", approvalId,
                    ex.getClass().getSimpleName());
        }
    }

    private Void recordFailureInTx(String approvalId, String errorType, boolean retryable,
                                   String errorMessage, LocalDateTime now) {
        ApprovalRow row = approvalRepository.findByIdForUpdate(approvalId).orElse(null);
        if (row == null || !"APPROVED".equals(row.status())) {
            return null;
        }
        if (!row.expiresAt().isAfter(now)) {
            lifecycleService.expireLocked(row, now, ApprovalEventService.SOURCE_WORKER);
            return null;
        }
        ApprovalConfigService.ApprovalConfig config = configService.load(row.storeId());
        int attempts = row.executionAttempts() + 1;
        if (retryable && attempts <= config.maxRetries()) {
            int updated = approvalRepository.markRetry(row.id(), row.version(), attempts,
                    errorType, errorMessage, now);
            if (updated != 1) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "审批重试状态并发冲突");
            }
            eventService.appendEvent(row.storeId(), row.id(), "EXECUTION_RETRY_SCHEDULED", null,
                    errorMessage, now);
            Map<String, Object> after = eventService.auditSnapshot(row, "APPROVED", errorMessage);
            after.put("execution_attempts", attempts);
            after.put("execution_error_type", errorType);
            after.put("execution_error_message", errorMessage);
            eventService.appendAudit(row.storeId(), row.id(), row.agentRunId(), "SYSTEM", null,
                    ApprovalEventService.SOURCE_WORKER, "APPROVAL_EXECUTION_RETRY_SCHEDULED",
                    Map.of("status", "APPROVED"), after);
            return null;
        }
        int updated = approvalRepository.markExecutionFailed(row.id(), row.version(), attempts,
                errorType, errorMessage, now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "审批失败状态并发冲突");
        }
        ActionHandler handler = handlerRegistry.find(row.actionType()).orElse(null);
        if (handler != null) {
            handler.onExecutionFailed(new ActionExecutionFailedContext(
                    row.storeId(), row.id(), row.actionType(), row.approvalMode(), row.bizType(),
                    row.bizId(), row.requesterUserId(), viewMapper.readJson(row.paramsJson()),
                    row.expectedBizVersion(), errorType, errorMessage, now));
        }
        eventService.appendEvent(row.storeId(), row.id(), "EXECUTION_FAILED", null, errorMessage, now);
        Map<String, Object> after = eventService.auditSnapshot(row, "EXECUTION_FAILED", errorMessage);
        after.put("execution_attempts", attempts);
        after.put("execution_error_type", errorType);
        after.put("execution_error_message", errorMessage);
        eventService.appendAudit(row.storeId(), row.id(), row.agentRunId(), "SYSTEM", null,
                ApprovalEventService.SOURCE_WORKER, "APPROVAL_EXECUTION_FAILED",
                Map.of("status", "APPROVED"), after);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approval_id", row.id());
        payload.put("action_type", row.actionType());
        payload.put("error_type", errorType);
        payload.put("error_message", errorMessage);
        eventService.appendOutbox("approval.execution_failed", row.storeId(), row.id(),
                row.version() + 1, payload);
        return null;
    }

    /**
     * Scans APPROVED approvals: attempts=0 or no retry event is due immediately; otherwise the
     * latest EXECUTION_RETRY_SCHEDULED.created_at + backoff[attempts-1] gates the next attempt.
     */
    public int scanDueExecutions(LocalDateTime now) {
        try (TraceContextScope ignored = TraceContextScope.ensure("sched-approval-execution")) {
            List<ApprovalRow> candidates = approvalRepository.findApprovedCandidates(batchSize);
            int dispatched = 0;
            for (ApprovalRow row : candidates) {
                if (!isDue(row, now)) {
                    continue;
                }
                dispatch(row.id(), now);
                dispatched++;
            }
            return dispatched;
        }
    }

    private boolean isDue(ApprovalRow row, LocalDateTime now) {
        if (row.executionAttempts() <= 0) {
            return true;
        }
        ApprovalEventRow latestRetry = approvalRepository.findLatestRetryEvent(row.id()).orElse(null);
        if (latestRetry == null) {
            return true;
        }
        ApprovalConfigService.ApprovalConfig config = configService.load(row.storeId());
        int backoffSeconds = config.backoffForAttempt(row.executionAttempts());
        LocalDateTime dueAt = latestRetry.createdAt().plusSeconds(backoffSeconds);
        return !now.isBefore(dueAt);
    }

    private ActionExecutionException classify(RuntimeException ex) {
        if (ex instanceof ActionExecutionException actionExecutionException) {
            return actionExecutionException;
        }
        if (ex instanceof ApiException apiException) {
            return ActionExecutionException.fromApi(apiException);
        }
        String message = ex.getMessage();
        return new ActionExecutionException("INTERNAL_ERROR", true,
                message == null || message.isBlank() ? "执行异常" : message);
    }

    private String toJson(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (JsonProcessingException ex) {
            throw new ActionExecutionException("APPROVAL_EXECUTION_FAILED", false, "执行结果序列化失败");
        }
    }

    private enum Phase1Outcome {
        EXECUTED, NOOP, EXPIRED
    }

    public record DispatchResult(boolean attempted, boolean executed, boolean failed) {
    }
}
