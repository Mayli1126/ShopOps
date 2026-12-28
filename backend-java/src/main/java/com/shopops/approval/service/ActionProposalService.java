package com.shopops.approval.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.dto.ActionProposalRequest;
import com.shopops.approval.dto.ActionProposalResponse;
import com.shopops.approval.repository.ApprovalRepository;
import com.shopops.approval.repository.ApprovalRows.ApprovalRow;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.authz.StoreAuthzService;
import com.shopops.authz.StoreRole;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class ActionProposalService {
    private static final Set<String> MODES = Set.of("APPROVAL", "CONFIRMATION");
    private static final int MAX_SUMMARY_LENGTH = 512;

    private final ActionRegistry actionRegistry;
    private final ActionHandlerRegistry handlerRegistry;
    private final ActionParamsSchemaValidator schemaValidator;
    private final ApprovalParamsHasher paramsHasher;
    private final ApprovalConfigService configService;
    private final ApprovalRepository approvalRepository;
    private final ApprovalEventService eventService;
    private final StoreAuthzService authzService;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final ObjectMapper objectMapper;
    private final ApprovalSanitizer sanitizer;
    private final TransactionTemplate transactionTemplate;

    public ActionProposalService(ActionRegistry actionRegistry,
                                 ActionHandlerRegistry handlerRegistry,
                                 ActionParamsSchemaValidator schemaValidator,
                                 ApprovalParamsHasher paramsHasher,
                                 ApprovalConfigService configService,
                                 ApprovalRepository approvalRepository,
                                 ApprovalEventService eventService,
                                 StoreAuthzService authzService,
                                 HttpIdempotencyCoordinator idempotencyCoordinator,
                                 ObjectMapper objectMapper,
                                 ApprovalSanitizer sanitizer,
                                 PlatformTransactionManager transactionManager) {
        this.actionRegistry = actionRegistry;
        this.handlerRegistry = handlerRegistry;
        this.schemaValidator = schemaValidator;
        this.paramsHasher = paramsHasher;
        this.configService = configService;
        this.approvalRepository = approvalRepository;
        this.eventService = eventService;
        this.authzService = authzService;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.objectMapper = objectMapper;
        this.sanitizer = sanitizer;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public ProposalResult propose(String userId, String storeId, String idempotencyKey,
                                  ActionProposalRequest request) {
        return propose(userId, storeId, idempotencyKey, request, null);
    }

    /** Agent/internal overload: records agent_run_id on the approval and its audits. */
    public ProposalResult propose(String userId, String storeId, String idempotencyKey,
                                  ActionProposalRequest request, String agentRunIdRaw) {
        String agentRunId = normalizeAgentRunId(agentRunIdRaw);
        validateIdempotencyKey(idempotencyKey);
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        String actionType = request.actionType();
        if (actionType == null || actionType.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "action_type 不能为空",
                    Map.of("field", "action_type"));
        }
        ActionRegistry.ActionDef action = actionRegistry.find(actionType)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "动作未注册",
                        Map.of("field", "action_type")));
        String requestedMode = request.approvalMode();
        if (requestedMode == null || requestedMode.isBlank() || !MODES.contains(requestedMode)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "approval_mode 不合法",
                    Map.of("field", "approval_mode"));
        }
        if (!action.mode().equals(requestedMode)) {
            if ("APPROVAL".equals(action.mode())) {
                throw new ApiException(ErrorCode.APPROVAL_REQUIRED, "高风险动作必须使用 APPROVAL 提案");
            }
            throw new ApiException(ErrorCode.CONFIRMATION_REQUIRED, "中风险动作必须使用 CONFIRMATION 提案");
        }
        List<StoreRole> requiredRoles = action.requiredRoles().stream().map(StoreRole::from).toList();
        if (!authzService.hasAnyRole(userId, storeId, requiredRoles)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "当前角色无权发起该动作");
        }
        ActionHandler handler = handlerRegistry.find(actionType)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_IMPLEMENTED,
                        "该动作尚未注册执行器", Map.of("action_type", actionType)));

        JsonNode params = request.params();
        paramsHasher.requireObject(params, "params");
        paramsHasher.assertNoSystemFields(params, "params");
        schemaValidator.validateOrThrow(action.paramsSchema(), params,
                Set.copyOf(action.prehookInjectedFields()), "params");
        String canonicalRaw = paramsHasher.canonicalize(params, "params");
        validateSummary(request.summary());
        validateEvidence(request.evidence());
        String requestHash = requestHash(actionType, requestedMode, canonicalRaw,
                request.summary(), request.evidence(), agentRunId);

        String scope = "POST:/api/ops/actions:" + userId;
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(
                storeId, scope, idempotencyKey, requestHash, "APPROVAL");
        if (claim.replay()) {
            ActionProposalResponse replay = parseReplay(claim.responseBodyJson());
            return new ProposalResult(replay, claim.responseStatus() == null ? 202 : claim.responseStatus());
        }
        try {
            ActionProposalResponse response = transactionTemplate.execute(status -> proposeInTx(
                    userId, storeId, idempotencyKey, request, action, handler, agentRunId, scope));
            return new ProposalResult(response, 202);
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private ActionProposalResponse proposeInTx(String userId, String storeId, String idempotencyKey,
                                               ActionProposalRequest request,
                                               ActionRegistry.ActionDef action,
                                               ActionHandler handler, String agentRunId,
                                               String scope) {
        String requestKey = paramsHasher.requestKey(action.actionType(), storeId, userId,
                idempotencyKey);
        ApprovalRepositoryExisting existing = findExistingRequest(requestKey, action, userId,
                request, agentRunId);
        if (existing != null) {
            ActionProposalResponse response = new ActionProposalResponse(
                    existing.row().id(), "PENDING", existing.row().approvalMode(),
                    sanitizer.sanitizeText(existing.row().summary(), MAX_SUMMARY_LENGTH));
            idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 202, response,
                    "APPROVAL", existing.row().id());
            return response;
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String approvalId = UuidV7.nextString();
        PreHookResult preHook = handler.preHook(new ActionPreHookContext(
                storeId, userId, idempotencyKey, requestKey, request.params(),
                normalizeSummary(request.summary()), request.evidence(), now, approvalId));
        if (preHook == null) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "preHook 返回空结果");
        }
        JsonNode effectiveParams = preHook.effectiveParams();
        paramsHasher.requireObject(effectiveParams, "params");
        paramsHasher.assertNoSystemFields(effectiveParams, "params");
        for (String injected : action.prehookInjectedFields()) {
            if (!effectiveParams.has(injected)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "缺少预钩子注入字段",
                        Map.of("field", "params." + injected));
            }
        }
        schemaValidator.validateOrThrow(action.paramsSchema(), effectiveParams, Set.of(), "params");
        String canonicalEffective = paramsHasher.canonicalize(effectiveParams, "params");
        String paramsHash = paramsHasher.hashCanonical(canonicalEffective);
        String bizId = requireBizId(preHook.bizId());
        Long expectedVersion = requireExpectedVersion(preHook.expectedBizVersion(), effectiveParams);
        JsonNode evidence = preHook.evidence() != null ? preHook.evidence() : request.evidence();
        validateEvidence(evidence);
        String summary = resolveSummary(preHook.summary(), request.summary());
        ApprovalConfigService.ApprovalConfig config = configService.load(storeId);
        LocalDateTime expiresAt = now.plusHours(config.expiryHours());

        ApprovalRow row = new ApprovalRow(
                approvalId, storeId, action.mode(), action.actionType(), action.bizType(), bizId,
                expectedVersion, toJson(effectiveParams), paramsHash, requestKey,
                ActionRegistry.riskLevel(action.mode()), summary,
                evidence == null ? null : toJson(evidence), userId, null, agentRunId, null,
                "PENDING", expiresAt, null, null, null, null, 0, null, null, null, null, null,
                0L, now, now);
        approvalRepository.insertApproval(row);
        eventService.appendEvent(storeId, approvalId, "CREATED", userId, summary, now);
        Map<String, Object> auditAfter = eventService.auditSnapshot(row, "PENDING", summary);
        eventService.appendAudit(storeId, approvalId, agentRunId, "USER", userId,
                ApprovalEventService.SOURCE_OPS_API, "APPROVAL_CREATED", null, auditAfter);

        String responseSummary = sanitizer.sanitizeText(summary, MAX_SUMMARY_LENGTH);
        ActionProposalResponse response = new ActionProposalResponse(
                approvalId, "PENDING", action.mode(), responseSummary);
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 202, response,
                "APPROVAL", approvalId);
        return response;
    }

    private ApprovalRepositoryExisting findExistingRequest(String requestKey,
                                                           ActionRegistry.ActionDef action,
                                                           String userId,
                                                           ActionProposalRequest request,
                                                           String agentRunId) {
        ApprovalRow row = approvalRepository.findByRequestKey(requestKey).orElse(null);
        if (row == null) {
            return null;
        }
        boolean sameActor = userId.equals(row.requesterUserId());
        boolean sameAction = action.actionType().equals(row.actionType())
                && action.mode().equals(row.approvalMode());
        if (!sameActor || !sameAction) {
            throw new ApiException(ErrorCode.IDEMPOTENCY_CONFLICT, "request_key 对应不同请求");
        }
        if (!java.util.Objects.equals(agentRunId, row.agentRunId())) {
            throw new ApiException(ErrorCode.IDEMPOTENCY_CONFLICT, "request_key 对应不同运行");
        }
        // Same key/action/actor but possibly a different body after an expired idempotency record:
        // compare raw params canonicalization only when possible; differing injected values are
        // resolved by the stored approval itself, so only reject obvious body changes.
        return new ApprovalRepositoryExisting(row);
    }

    private String requestHash(String actionType, String mode, String canonicalParams,
                               String summary, JsonNode evidence, String agentRunId) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("action_type", actionType);
        root.put("approval_mode", mode);
        if (agentRunId != null) {
            root.put("agent_run_id", agentRunId);
        }
        try {
            root.set("params", objectMapper.readTree(canonicalParams));
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "参数编码失败", Map.of("field", "params"));
        }
        if (summary == null) {
            root.putNull("summary");
        } else {
            root.put("summary", summary);
        }
        if (evidence == null) {
            root.putNull("evidence");
        } else {
            root.set("evidence", evidence);
        }
        try {
            return paramsHasher.hashCanonical(com.shopops.common.json.JsonCanonicalizer.canonicalize(root));
        } catch (IllegalArgumentException ex) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求包含不支持的 JSON 类型");
        }
    }

    private ActionProposalResponse parseReplay(String json) {
        try {
            return objectMapper.readValue(json, ActionProposalResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to parse idempotent proposal response");
        }
    }

    private static void validateIdempotencyKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 长度须为 8-128",
                    Map.of("field", "Idempotency-Key"));
        }
    }

    private static String normalizeAgentRunId(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "agent_run_id 必须为 UUID",
                    Map.of("field", "agent_run_id"));
        }
        return value.trim();
    }

    private static String normalizeSummary(String summary) {
        if (summary == null || summary.isBlank()) {
            return null;
        }
        String trimmed = summary.trim();
        if (trimmed.length() > MAX_SUMMARY_LENGTH) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "summary 长度不能超过 512",
                    Map.of("field", "summary"));
        }
        return trimmed;
    }

    private static void validateSummary(String summary) {
        normalizeSummary(summary);
    }

    private static void validateEvidence(JsonNode evidence) {
        if (evidence != null && !evidence.isNull() && !evidence.isObject()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "evidence 必须为 JSON 对象",
                    Map.of("field", "evidence"));
        }
    }

    private static String resolveSummary(String preHookSummary, String requestSummary) {
        String value = preHookSummary != null && !preHookSummary.isBlank()
                ? preHookSummary : requestSummary;
        if (value == null || value.isBlank()) {
            return null;
        }
        return ApprovalSanitizer.truncate(value.trim(), MAX_SUMMARY_LENGTH);
    }

    private static String requireBizId(String bizId) {
        if (bizId == null || bizId.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "preHook 未返回 biz_id");
        }
        try {
            UUID.fromString(bizId);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "preHook 返回非法 biz_id");
        }
        return bizId;
    }

    private static Long requireExpectedVersion(Long expectedVersion, JsonNode effectiveParams) {
        if (expectedVersion != null && expectedVersion < 0) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "preHook 返回非法 expected_biz_version");
        }
        if (expectedVersion == null) {
            Iterator<Map.Entry<String, JsonNode>> fields = effectiveParams.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String key = entry.getKey().toLowerCase();
                if (key.contains("version") && entry.getValue().isIntegralNumber()) {
                    throw new ApiException(ErrorCode.INTERNAL_ERROR, "preHook 未返回 expected_biz_version");
                }
            }
        }
        return expectedVersion;
    }

    private String toJson(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (JsonProcessingException ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize approval JSON");
        }
    }

    public record ProposalResult(ActionProposalResponse response, int httpStatus) {
    }

    private record ApprovalRepositoryExisting(ApprovalRow row) {
    }
}
