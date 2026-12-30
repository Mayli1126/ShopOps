package com.shopops.approval.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.dto.ApprovalDecisionResponse;
import com.shopops.approval.dto.ApprovalEventResponse;
import com.shopops.approval.dto.ApprovalResponse;
import com.shopops.approval.repository.ApprovalRepository;
import com.shopops.approval.repository.ApprovalRows.ApprovalEventRow;
import com.shopops.approval.repository.ApprovalRows.ApprovalRow;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.authz.Permission;
import com.shopops.authz.StoreAuthzService;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.common.json.JsonCanonicalizer;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class ApprovalService {
    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);
    private static final Set<String> STATUSES = Set.of(
            "PENDING", "APPROVED", "REJECTED", "REVISION_REQUESTED", "CANCELLED", "EXPIRED",
            "EXECUTED", "EXECUTION_FAILED");
    private static final Set<String> MODES = Set.of("APPROVAL", "CONFIRMATION");
    private static final Set<String> BIZ_TYPES = Set.of(
            "ad_campaign", "ad_import_batch", "coupon", "flash_sale_activity", "inventory",
            "order", "product", "sku", "support_ticket");
    private static final int MAX_COMMENT_LENGTH = 1024;

    private final ApprovalRepository approvalRepository;
    private final ApprovalViewMapper viewMapper;
    private final ApprovalLifecycleService lifecycleService;
    private final ApprovalEventService eventService;
    private final ActionHandlerRegistry handlerRegistry;
    private final ApprovalParamsHasher paramsHasher;
    private final StoreAuthzService authzService;
    private final SecurityAuditService securityAuditService;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final ApprovalExecutionDispatcher executionDispatcher;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public ApprovalService(ApprovalRepository approvalRepository,
                           ApprovalViewMapper viewMapper,
                           ApprovalLifecycleService lifecycleService,
                           ApprovalEventService eventService,
                           ActionHandlerRegistry handlerRegistry,
                           ApprovalParamsHasher paramsHasher,
                           StoreAuthzService authzService,
                           SecurityAuditService securityAuditService,
                           HttpIdempotencyCoordinator idempotencyCoordinator,
                           ApprovalExecutionDispatcher executionDispatcher,
                           ObjectMapper objectMapper,
                           PlatformTransactionManager transactionManager) {
        this.approvalRepository = approvalRepository;
        this.viewMapper = viewMapper;
        this.lifecycleService = lifecycleService;
        this.eventService = eventService;
        this.handlerRegistry = handlerRegistry;
        this.paramsHasher = paramsHasher;
        this.authzService = authzService;
        this.securityAuditService = securityAuditService;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.executionDispatcher = executionDispatcher;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public PageResult<ApprovalResponse> listApprovals(String userId, String storeId, String statusRaw,
                                                       String modeRaw, String bizTypeRaw, Integer page,
                                                       Integer pageSize, String sortRaw) {
        requireReadPermission(userId, storeId);
        PageQuery query = validatePage(page, pageSize);
        String sort = validateSort(sortRaw);
        String status = validateEnumFilter(statusRaw, STATUSES, "status");
        String mode = validateEnumFilter(modeRaw, MODES, "mode");
        String bizType = validateEnumFilter(bizTypeRaw, BIZ_TYPES, "biz_type");
        long total = approvalRepository.count(storeId, status, mode, bizType);
        List<ApprovalResponse> items = approvalRepository
                .list(storeId, status, mode, bizType, sort, query.pageSize(), query.offset())
                .stream().map(viewMapper::toResponse).toList();
        return PageResult.of(items, total, query);
    }

    public ApprovalResponse getApproval(String userId, String storeId, String id) {
        requireReadPermission(userId, storeId);
        ApprovalRow row = requireStoreApproval(userId, storeId, id, true);
        return viewMapper.toResponse(row);
    }

    public PageResult<ApprovalEventResponse> listEvents(String userId, String storeId, String id,
                                                         Integer page, Integer pageSize) {
        requireReadPermission(userId, storeId);
        PageQuery query = validatePage(page, pageSize);
        ApprovalRow row = requireStoreApproval(userId, storeId, id, true);
        long total = approvalRepository.countEvents(row.id());
        List<ApprovalEventResponse> items = approvalRepository
                .listEvents(row.id(), query.pageSize(), query.offset())
                .stream().map(viewMapper::toEventResponse).toList();
        return PageResult.of(items, total, query);
    }

    public ApprovalDecisionResponse approve(String userId, String storeId, String approvalId,
                                            String idempotencyKey, String comment) {
        return decide(DecisionAction.APPROVE, userId, storeId, approvalId, idempotencyKey,
                normalizeOptional(comment, "comment"));
    }

    public ApprovalDecisionResponse confirm(String userId, String storeId, String approvalId,
                                            String idempotencyKey, String comment) {
        return decide(DecisionAction.CONFIRM, userId, storeId, approvalId, idempotencyKey,
                normalizeOptional(comment, "comment"));
    }

    public ApprovalDecisionResponse reject(String userId, String storeId, String approvalId,
                                           String idempotencyKey, String reason) {
        return decide(DecisionAction.REJECT, userId, storeId, approvalId, idempotencyKey,
                requireReason(reason, "reason"));
    }

    public ApprovalDecisionResponse requestRevision(String userId, String storeId, String approvalId,
                                                    String idempotencyKey, String reason) {
        return decide(DecisionAction.REQUEST_REVISION, userId, storeId, approvalId, idempotencyKey,
                requireReason(reason, "reason"));
    }

    public ApprovalDecisionResponse cancel(String userId, String storeId, String approvalId,
                                           String idempotencyKey, String reason) {
        return decide(DecisionAction.CANCEL, userId, storeId, approvalId, idempotencyKey,
                normalizeOptional(reason, "reason"));
    }

    private ApprovalDecisionResponse decide(DecisionAction action, String userId, String storeId,
                                            String approvalId, String idempotencyKey, String text) {
        validateIdempotencyKey(idempotencyKey);
        if (!isUuid(approvalId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "审批不存在");
        }
        requireReadPermission(userId, storeId);
        String scope = "POST:/api/ops/approvals/" + approvalId + "/" + action.path + ":" + userId;
        String requestHash = decisionRequestHash(action, text);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                storeId, scope, idempotencyKey, requestHash, "APPROVAL");
        if (claim.replay()) {
            return parseReplay(claim.responseBodyJson());
        }
        try {
            DecisionOutcome outcome = transactionTemplate.execute(tx -> decideInTx(
                    action, userId, storeId, approvalId, text));
            if (outcome == null) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR, "Null decision outcome");
            }
            if (outcome.errorCode() != null) {
                throw new ApiException(outcome.errorCode(), outcome.errorMessage(),
                        outcome.errorDetails());
            }
            ApprovalDecisionResponse response = outcome.response();
            if (outcome.dispatch()) {
                try {
                    executionDispatcher.dispatch(approvalId, LocalDateTime.now(ZoneOffset.UTC));
                } catch (RuntimeException ex) {
                    log.warn("Synchronous approval dispatch failed; scheduler will recover: {}",
                            ex.getClass().getSimpleName());
                }
                ApprovalRow latest = approvalRepository.findById(approvalId).orElse(null);
                if (latest != null) {
                    response = viewMapper.toDecisionResponse(latest);
                }
            }
            try {
                idempotencyCoordinator.complete(scope, idempotencyKey, 200, response,
                        "APPROVAL", approvalId);
            } catch (RuntimeException ex) {
                log.warn("Failed to complete decision idempotency record: {}",
                        ex.getClass().getSimpleName());
            }
            return response;
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private DecisionOutcome decideInTx(DecisionAction action, String userId, String storeId,
                                       String approvalId, String text) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        ApprovalRow row = approvalRepository.findByIdForUpdate(approvalId).orElse(null);
        if (row == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "审批不存在");
        }
        if (!storeId.equals(row.storeId())) {
            securityAuditService.recordAccessDenied(row.storeId(), userId,
                    ApprovalEventService.SOURCE_OPS_API, "APPROVAL_CROSS_STORE_ACCESS",
                    "approval_belongs_to_other_store", null);
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        if (action == DecisionAction.APPROVE && !"APPROVAL".equals(row.approvalMode())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "该审批不是 APPROVAL 模式",
                    Map.of("approval_mode", row.approvalMode()));
        }
        if (action == DecisionAction.CONFIRM && !"CONFIRMATION".equals(row.approvalMode())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "该审批不是 CONFIRMATION 模式",
                    Map.of("approval_mode", row.approvalMode()));
        }
        if (action == DecisionAction.CANCEL) {
            if (!userId.equals(row.requesterUserId())) {
                throw new ApiException(ErrorCode.FORBIDDEN, "仅申请人可取消审批");
            }
        } else {
            authzService.assertCanDecideApproval(storeId, userId, row.requesterUserId(),
                    row.approvalMode());
        }
        if (("PENDING".equals(row.status()) || "APPROVED".equals(row.status()))
                && !row.expiresAt().isAfter(now)) {
            lifecycleService.expireLocked(row, now, ApprovalEventService.SOURCE_OPS_API);
            return DecisionOutcome.error(ErrorCode.APPROVAL_EXPIRED,
                    ErrorCode.APPROVAL_EXPIRED.description(), Map.of("approval_id", row.id()));
        }
        if ("EXPIRED".equals(row.status())) {
            return DecisionOutcome.error(ErrorCode.APPROVAL_EXPIRED,
                    ErrorCode.APPROVAL_EXPIRED.description(), Map.of("approval_id", row.id()));
        }
        if ("EXECUTED".equals(row.status())) {
            throw new ApiException(ErrorCode.APPROVAL_CONSUMED, "审批已消费",
                    Map.of("status", row.status()));
        }
        if (action == DecisionAction.CANCEL) {
            if (!"PENDING".equals(row.status()) && !"APPROVED".equals(row.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "当前审批状态不可取消",
                        Map.of("status", row.status()));
            }
        } else if (!"PENDING".equals(row.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "当前审批状态不可决策",
                    Map.of("status", row.status()));
        }
        if (action == DecisionAction.APPROVE || action == DecisionAction.CONFIRM) {
            assertParamsUnchanged(row);
            validateDecisionWithHandler(row, userId, text, now);
        }
        Transition transition = transitionFor(action);
        int updated = approvalRepository.transitionDecision(row.id(), row.status(),
                transition.newStatus(), userId, now, text, row.version(), now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "审批状态并发冲突");
        }
        long newVersion = row.version() + 1;
        lifecycleService.notifyDecision(row, transition.hookStatus(), userId, text, now);
        eventService.appendEvent(row.storeId(), row.id(), transition.eventType(), userId, text, now);
        Map<String, Object> auditAfter = eventService.auditSnapshot(row, transition.newStatus(), text);
        if (StoreAuthzService.APPROVAL_MODE_APPROVAL.equals(row.approvalMode())
                && StoreAuthzService.isSelfApproval(userId, row.requesterUserId())) {
            auditAfter.put("self_approved", true);
        }
        eventService.appendAudit(row.storeId(), row.id(), row.agentRunId(), "USER", userId,
                ApprovalEventService.SOURCE_OPS_API, transition.auditAction(),
                Map.of("status", row.status()),
                auditAfter);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approval_id", row.id());
        payload.put("approval_mode", row.approvalMode());
        payload.put("action_type", row.actionType());
        payload.put("status", transition.newStatus());
        eventService.appendOutbox("approval.decided", row.storeId(), row.id(), newVersion, payload);
        if (action == DecisionAction.APPROVE || action == DecisionAction.CONFIRM) {
            return DecisionOutcome.dispatch(new ApprovalDecisionResponse(
                    row.id(), "APPROVED", false, null));
        }
        return DecisionOutcome.done(new ApprovalDecisionResponse(
                row.id(), transition.newStatus(), false, null));
    }

    private void assertParamsUnchanged(ApprovalRow row) {
        String recomputed = paramsHasher.hash(viewMapper.readJson(row.paramsJson()));
        if (!recomputed.equals(row.paramsHash())) {
            throw new ApiException(ErrorCode.APPROVAL_PARAMS_CHANGED, "审批参数哈希不一致",
                    Map.of("approval_id", row.id()));
        }
    }

    private void validateDecisionWithHandler(ApprovalRow row, String actorUserId, String comment,
                                             LocalDateTime now) {
        ActionHandler handler = handlerRegistry.find(row.actionType()).orElse(null);
        if (handler == null) {
            return;
        }
        try {
            handler.validateDecision(new ActionDecisionContext(
                    row.storeId(), row.id(), row.actionType(), row.approvalMode(), actorUserId,
                    row.requesterUserId(), row.bizType(), row.bizId(), row.expectedBizVersion(),
                    viewMapper.readJson(row.paramsJson()), "APPROVED", comment, now));
        } catch (ActionExecutionException ex) {
            ErrorCode code;
            try {
                code = ErrorCode.fromCode(ex.getErrorType());
            } catch (IllegalArgumentException ignored) {
                code = ErrorCode.STATE_CONFLICT;
            }
            throw new ApiException(code, ex.safeMessage());
        }
    }

    private static Transition transitionFor(DecisionAction action) {
        return switch (action) {
            case APPROVE -> new Transition("APPROVED", "APPROVED", "APPROVAL_APPROVED", "APPROVED");
            case CONFIRM -> new Transition("APPROVED", "CONFIRMED", "APPROVAL_CONFIRMED", "APPROVED");
            case REJECT -> new Transition("REJECTED", "REJECTED", "APPROVAL_REJECTED", "REJECTED");
            case REQUEST_REVISION -> new Transition("REVISION_REQUESTED", "REVISION_REQUESTED",
                    "APPROVAL_REVISION_REQUESTED", "REVISION_REQUESTED");
            case CANCEL -> new Transition("CANCELLED", "CANCELLED", "APPROVAL_CANCELLED", "CANCELLED");
        };
    }

    private ApprovalRow requireStoreApproval(String userId, String storeId, String id,
                                             boolean auditCrossStore) {
        if (!isUuid(id)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "审批不存在");
        }
        ApprovalRow row = approvalRepository.findById(id).orElse(null);
        if (row == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "审批不存在");
        }
        if (!storeId.equals(row.storeId())) {
            if (auditCrossStore) {
                securityAuditService.recordAccessDenied(row.storeId(), userId,
                        ApprovalEventService.SOURCE_OPS_API, "APPROVAL_CROSS_STORE_ACCESS",
                        "approval_belongs_to_other_store", null);
            }
            throw new ApiException(ErrorCode.CROSS_STORE_ACCESS, ErrorCode.CROSS_STORE_ACCESS.description());
        }
        return row;
    }

    private void requireReadPermission(String userId, String storeId) {
        if (!authzService.hasPermission(userId, storeId, Permission.OPS_READ)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "无权读取审批");
        }
    }

    private String decisionRequestHash(DecisionAction action, String text) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("decision", action.path);
        if (text == null) {
            root.putNull("text");
        } else {
            root.put("text", text);
        }
        try {
            return paramsHasher.hashCanonical(JsonCanonicalizer.canonicalize(root));
        } catch (IllegalArgumentException ex) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求包含不支持的 JSON 类型");
        }
    }

    private ApprovalDecisionResponse parseReplay(String json) {
        try {
            return objectMapper.readValue(json, ApprovalDecisionResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR,
                    "Failed to parse idempotent decision response");
        }
    }

    private static void validateIdempotencyKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 长度须为 8-128",
                    Map.of("field", "Idempotency-Key"));
        }
    }

    private static String normalizeOptional(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() > MAX_COMMENT_LENGTH) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 长度不能超过 1024",
                    Map.of("field", field));
        }
        return trimmed;
    }

    private static String requireReason(String value, String field) {
        String normalized = normalizeOptional(value, field);
        if (normalized == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "reason 不能为空",
                    Map.of("field", field));
        }
        return normalized;
    }

    private static PageQuery validatePage(Integer page, Integer pageSize) {
        PageQuery query = PageQuery.of(page, pageSize);
        if (query.page() < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "page 必须大于等于 1",
                    Map.of("field", "page"));
        }
        if (query.pageSize() < 1 || query.pageSize() > PageQuery.MAX_PAGE_SIZE) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "page_size 超出范围",
                    Map.of("field", "page_size"));
        }
        return query;
    }

    private static String validateSort(String sort) {
        if (sort == null || sort.isBlank()) {
            return "-created_at";
        }
        String value = sort.trim();
        if (!"created_at".equals(value) && !"-created_at".equals(value)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "排序字段仅支持 created_at",
                    Map.of("field", "sort", "allowed", "created_at,-created_at"));
        }
        return value;
    }

    private static String validateEnumFilter(String value, Set<String> allowed, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (!allowed.contains(trimmed)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "筛选值不合法",
                    Map.of("field", field));
        }
        return trimmed;
    }

    private static boolean isUuid(String value) {
        if (value == null || value.length() != 36) {
            return false;
        }
        try {
            UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private enum DecisionAction {
        APPROVE("approve"),
        CONFIRM("confirm"),
        REJECT("reject"),
        REQUEST_REVISION("request-revision"),
        CANCEL("cancel");

        private final String path;

        DecisionAction(String path) {
            this.path = path;
        }
    }

    private record Transition(String newStatus, String eventType, String auditAction,
                              String hookStatus) {
    }

    private record DecisionOutcome(ApprovalDecisionResponse response, ErrorCode errorCode,
                                   String errorMessage, Map<String, Object> errorDetails,
                                   boolean dispatch) {
        static DecisionOutcome done(ApprovalDecisionResponse response) {
            return new DecisionOutcome(response, null, null, Map.of(), false);
        }

        static DecisionOutcome dispatch(ApprovalDecisionResponse response) {
            return new DecisionOutcome(response, null, null, Map.of(), true);
        }

        static DecisionOutcome error(ErrorCode code, String message, Map<String, Object> details) {
            return new DecisionOutcome(null, code, message, details, false);
        }
    }
}
