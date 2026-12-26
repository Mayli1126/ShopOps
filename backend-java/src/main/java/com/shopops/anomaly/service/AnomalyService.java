package com.shopops.anomaly.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.anomaly.dto.AnomalyActionRequest;
import com.shopops.anomaly.dto.AnomalyActionResponse;
import com.shopops.anomaly.dto.AnomalyPlanRequest;
import com.shopops.anomaly.dto.AnomalyReasonRequest;
import com.shopops.anomaly.dto.AnomalyTicketResponse;
import com.shopops.anomaly.repository.AnomalyRepository;
import com.shopops.anomaly.repository.AnomalyRows.ActionRow;
import com.shopops.anomaly.repository.AnomalyRows.TicketRow;
import com.shopops.approval.service.ApprovalSanitizer;
import com.shopops.authz.StoreRole;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** T17 order anomaly ticket queries, state transitions, plan and direct human actions. */
@Service
public class AnomalyService {
    public static final Set<String> TYPES = Set.of(
            "LATE_SHIPMENT", "LOGISTICS_STALLED", "REFUND_SURGE", "AMOUNT_MISMATCH",
            "STATE_INCONSISTENCY", "PAYMENT_EXCEPTION");
    public static final Set<String> STATUSES = Set.of(
            "OPEN", "ANALYZING", "PENDING_APPROVAL", "PENDING_CONFIRMATION", "EXECUTING",
            "VERIFYING", "CLOSED", "REJECTED", "FAILED", "REPLAN", "MANUAL");
    public static final Set<String> RISKS = Set.of("HIGH", "MEDIUM", "LOW");
    public static final Set<String> PRIORITIES = Set.of("P1", "P2", "P3");
    private static final List<StoreRole> ACK_ROLES = List.of(StoreRole.STORE_ADMIN, StoreRole.OPS);
    private static final List<StoreRole> APPROVER_ROLES = List.of(
            StoreRole.STORE_ADMIN, StoreRole.OPS, StoreRole.APPROVER);
    private static final List<StoreRole> DIRECT_ACTION_ROLES = List.of(
            StoreRole.STORE_ADMIN, StoreRole.OPS, StoreRole.CS);

    private final AnomalyRepository repository;
    private final OrderAnomalyActionSupport actionSupport;
    private final OpsSupport support;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final ApprovalSanitizer sanitizer;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public AnomalyService(AnomalyRepository repository,
                          OrderAnomalyActionSupport actionSupport,
                          OpsSupport support,
                          SecurityAuditService securityAuditService,
                          OutboxEventService outboxEventService,
                          ApprovalSanitizer sanitizer,
                          ObjectMapper objectMapper,
                          PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.actionSupport = actionSupport;
        this.support = support;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.sanitizer = sanitizer;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public PageResult<AnomalyTicketResponse> list(String userId, String storeId, String fromRaw,
                                                  String toRaw, String statusRaw,
                                                  String anomalyTypeRaw, String riskRaw,
                                                  String priorityRaw, Integer page,
                                                  Integer pageSize, String sort) {
        support.requireRead(userId, storeId);
        LocalDateTime from = fromRaw == null || fromRaw.isBlank() ? null
                : OpsSupport.parseDateTime(fromRaw, "from");
        LocalDateTime to = toRaw == null || toRaw.isBlank() ? null
                : OpsSupport.parseDateTime(toRaw, "to");
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "from 不能晚于 to",
                    Map.of("field", "from"));
        }
        String status = OpsSupport.validateEnum(statusRaw, "status", STATUSES, true);
        String anomalyType = OpsSupport.validateEnum(anomalyTypeRaw, "anomaly_type", TYPES, true);
        String risk = OpsSupport.validateEnum(riskRaw, "risk_level", RISKS, true);
        String priority = OpsSupport.validateEnum(priorityRaw, "priority", PRIORITIES, true);
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        String sortValue = OpsSupport.validateSort(sort);
        long total = repository.count(storeId, from, to, status, anomalyType, risk, priority);
        List<AnomalyTicketResponse> items = repository
                .list(storeId, from, to, status, anomalyType, risk, priority, sortValue,
                        query.pageSize(), query.offset()).stream()
                .map(this::toResponse)
                .toList();
        return PageResult.of(items, total, query);
    }

    public AnomalyTicketResponse detail(String userId, String storeId, String ticketId) {
        support.requireRead(userId, storeId);
        TicketRow ticket = requireTicketSnapshot(userId, storeId, ticketId,
                "/api/ops/order-anomalies/" + ticketId);
        return toResponse(ticket);
    }

    public AnomalyTicketResponse ack(String userId, String storeId, String ticketId) {
        support.requireAnyRole(userId, storeId, ACK_ROLES);
        TicketRow snapshot = requireTicketSnapshot(userId, storeId, ticketId,
                "/api/ops/order-anomalies/" + ticketId + "/ack");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        TicketRow updated = transactionTemplate.execute(tx -> {
            TicketRow ticket = repository.findByIdForUpdate(ticketId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "异常工单不存在"));
            if (!storeId.equals(ticket.storeId())) {
                support.crossStore(userId, ticket.storeId(), "anomaly_belongs_to_other_store",
                        "/api/ops/order-anomalies/" + ticketId + "/ack");
            }
            if ("ANALYZING".equals(ticket.status())) {
                return ticket;
            }
            if (!"OPEN".equals(ticket.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "当前异常状态不可确认",
                        Map.of("status", ticket.status()));
            }
            int count = repository.updateStatus(ticket.id(), ticket.version(), "ANALYZING", null,
                    null, ticket.activeKey(), now);
            if (count != 1) {
                throw new ApiException(ErrorCode.VERSION_CONFLICT, "异常工单版本并发冲突");
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", "OPEN");
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("anomaly_ticket_id", ticket.id());
            after.put("status", "ANALYZING");
            after.put("version", ticket.version() + 1);
            securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                    "ANOMALY_TICKET", ticket.id(), "ANOMALY_ACKNOWLEDGED", before, after);
            return repository.findById(ticket.id()).orElse(ticket);
        });
        return toResponse(updated == null ? snapshot : updated);
    }

    public AnomalyTicketResponse manualTakeover(String userId, String storeId, String ticketId,
                                                AnomalyReasonRequest request) {
        support.requireAnyRole(userId, storeId, APPROVER_ROLES);
        String reason = requireReason(request == null ? null : request.reason());
        requireTicketSnapshot(userId, storeId, ticketId,
                "/api/ops/order-anomalies/" + ticketId + "/manual-takeover");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        TicketRow updated = transactionTemplate.execute(tx -> {
            TicketRow ticket = repository.findByIdForUpdate(ticketId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "异常工单不存在"));
            if (!storeId.equals(ticket.storeId())) {
                support.crossStore(userId, ticket.storeId(), "anomaly_belongs_to_other_store",
                        "/api/ops/order-anomalies/" + ticketId + "/manual-takeover");
            }
            if ("CLOSED".equals(ticket.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "已关闭异常工单不可转人工",
                        Map.of("status", "CLOSED"));
            }
            if ("MANUAL".equals(ticket.status())) {
                return ticket;
            }
            String safeReason = sanitizer.sanitizeText(reason, 512);
            int count = repository.updateStatus(ticket.id(), ticket.version(), "MANUAL", null,
                    null, ticket.activeKey(), now);
            if (count != 1) {
                throw new ApiException(ErrorCode.VERSION_CONFLICT, "异常工单版本并发冲突");
            }
            String actionId = UuidV7.nextString();
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("reason", safeReason);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("status", "MANUAL");
            result.put("anomaly_ticket_id", ticket.id());
            repository.insertAction(actionId, ticket.id(), storeId, "MANUAL_TAKEOVER",
                    toJson(params), "EXECUTED", null, toJson(result), userId, now, now);
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", ticket.status());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("anomaly_ticket_id", ticket.id());
            after.put("status", "MANUAL");
            after.put("action_id", actionId);
            after.put("reason", safeReason);
            after.put("version", ticket.version() + 1);
            securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                    "ANOMALY_TICKET", ticket.id(), "ANOMALY_MANUAL_TAKEOVER", before, after);
            emitActionExecuted(storeId, ticket.id(), "MANUAL_TAKEOVER", actionId, null);
            return repository.findById(ticket.id()).orElse(ticket);
        });
        return toResponse(updated);
    }

    public AnomalyTicketResponse close(String userId, String storeId, String ticketId,
                                       AnomalyReasonRequest request) {
        support.requireAnyRole(userId, storeId, APPROVER_ROLES);
        String reason = requireReason(request == null ? null : request.reason());
        requireTicketSnapshot(userId, storeId, ticketId,
                "/api/ops/order-anomalies/" + ticketId + "/close");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        TicketRow updated = transactionTemplate.execute(tx -> {
            TicketRow ticket = repository.findByIdForUpdate(ticketId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "异常工单不存在"));
            if (!storeId.equals(ticket.storeId())) {
                support.crossStore(userId, ticket.storeId(), "anomaly_belongs_to_other_store",
                        "/api/ops/order-anomalies/" + ticketId + "/close");
            }
            if ("CLOSED".equals(ticket.status())) {
                return ticket;
            }
            String safeReason = sanitizer.sanitizeText(reason, 512);
            long executedActions = repository.countActionsByTicket(ticket.id(), "EXECUTED");
            int count = repository.updateStatus(ticket.id(), ticket.version(), "CLOSED", now,
                    safeReason, null, now);
            if (count != 1) {
                throw new ApiException(ErrorCode.VERSION_CONFLICT, "异常工单版本并发冲突");
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", ticket.status());
            before.put("active_key", ticket.activeKey());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("anomaly_ticket_id", ticket.id());
            after.put("status", "CLOSED");
            after.put("reason", safeReason);
            after.put("executed_action_count", executedActions);
            after.put("plan_present", ticket.planJson() != null);
            after.put("active_key_released", true);
            after.put("version", ticket.version() + 1);
            securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                    "ANOMALY_TICKET", ticket.id(), "ANOMALY_CLOSED", before, after);
            return repository.findById(ticket.id()).orElse(ticket);
        });
        return toResponse(updated);
    }

    public AnomalyTicketResponse savePlan(String userId, String storeId, String ticketId,
                                          AnomalyPlanRequest request) {
        support.requireWriteRole(userId, storeId);
        if (request == null || request.planJson() == null || !request.planJson().isObject()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "plan_json 必须为对象",
                    Map.of("field", "plan_json"));
        }
        requireTicketSnapshot(userId, storeId, ticketId,
                "/api/ops/order-anomalies/" + ticketId + "/plan");
        JsonNode safePlan = sanitizer.sanitizeJson(request.planJson());
        String planJson = toJson(safePlan);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        TicketRow updated = transactionTemplate.execute(tx -> {
            TicketRow ticket = repository.findByIdForUpdate(ticketId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "异常工单不存在"));
            if (!storeId.equals(ticket.storeId())) {
                support.crossStore(userId, ticket.storeId(), "anomaly_belongs_to_other_store",
                        "/api/ops/order-anomalies/" + ticketId + "/plan");
            }
            if ("CLOSED".equals(ticket.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "已关闭异常工单不可保存计划",
                        Map.of("status", "CLOSED"));
            }
            int count = repository.updatePlan(ticket.id(), ticket.version(), planJson, now);
            if (count != 1) {
                throw new ApiException(ErrorCode.VERSION_CONFLICT, "异常工单版本并发冲突");
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("plan_json", parseJson(ticket.planJson()));
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("anomaly_ticket_id", ticket.id());
            after.put("plan_json", safePlan);
            after.put("version", ticket.version() + 1);
            securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                    "ANOMALY_TICKET", ticket.id(), "ANOMALY_PLAN_SAVED", before, after);
            return repository.findById(ticket.id()).orElse(ticket);
        });
        return toResponse(updated);
    }

    public AnomalyActionResponse executeAction(String userId, String storeId, String ticketId,
                                               AnomalyActionRequest request) {
        support.requireAnyRole(userId, storeId, DIRECT_ACTION_ROLES);
        TicketRow snapshot = requireTicketSnapshot(userId, storeId, ticketId,
                "/api/ops/order-anomalies/" + ticketId + "/actions");
        if (request == null || request.actionType() == null
                || !OrderAnomalyActionSupport.ACTIONS.contains(request.actionType())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "action_type 不合法",
                    Map.of("field", "action_type"));
        }
        if (request.params() == null || !request.params().isObject()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "params 必须为对象",
                    Map.of("field", "params"));
        }
        if ("CLOSED".equals(snapshot.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "已关闭异常工单不可执行动作",
                    Map.of("status", "CLOSED"));
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        ActionRow action = transactionTemplate.execute(tx -> actionSupport.executeForDirect(
                storeId, userId, snapshot, request.actionType(), request.params(), now));
        if (action == null) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "异常动作执行失败");
        }
        return OrderAnomalyActionSupport.toActionResponse(action);
    }

    private TicketRow requireTicketSnapshot(String userId, String storeId, String ticketId,
                                            String path) {
        OpsSupport.requireUuidPath(ticketId, "异常工单不存在");
        TicketRow ticket = repository.findById(ticketId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "异常工单不存在"));
        if (!storeId.equals(ticket.storeId())) {
            support.crossStore(userId, ticket.storeId(), "anomaly_belongs_to_other_store", path);
        }
        return ticket;
    }

    private AnomalyTicketResponse toResponse(TicketRow row) {
        List<AnomalyActionResponse> actions = repository.findActionsByTicket(row.id()).stream()
                .map(OrderAnomalyActionSupport::toActionResponse).toList();
        return new AnomalyTicketResponse(row.id(), row.storeId(), row.anomalyType(),
                row.scopeType(), row.scopeId(), row.orderId(), row.riskLevel(), row.priority(),
                row.status(), parseJson(row.evidenceJson()), parseJson(row.planJson()),
                row.firstDetectedAt(), row.lastDetectedAt(), row.closedAt(), row.closeReason(),
                row.version(), actions);
    }

    private void emitActionExecuted(String storeId, String ticketId, String actionType,
                                    String actionId, String approvalId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("anomaly_ticket_id", ticketId);
        payload.put("action_type", actionType);
        payload.put("status", "EXECUTED");
        payload.put("approval_id", approvalId);
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "anomaly.action.executed", storeId, "ANOMALY_ACTION", actionId, 1L, payload,
                null));
    }

    private JsonNode parseJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null && node.isObject() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize anomaly JSON");
        }
    }

    private static String requireReason(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "reason 不能为空",
                    Map.of("field", "reason"));
        }
        String reason = raw.trim();
        if (reason.length() > 512) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "reason 长度不能超过 512",
                    Map.of("field", "reason"));
        }
        return reason;
    }
}
