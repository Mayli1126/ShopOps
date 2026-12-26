package com.shopops.anomaly.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.anomaly.dto.AnomalyActionResponse;
import com.shopops.anomaly.repository.AnomalyRepository;
import com.shopops.anomaly.repository.AnomalyRows.ActionRow;
import com.shopops.anomaly.repository.AnomalyRows.TicketRow;
import com.shopops.approval.service.ActionParamsSchemaValidator;
import com.shopops.approval.service.ActionRegistry;
import com.shopops.approval.service.ApprovalSanitizer;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.support.OpsSupport;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderRow;
import com.shopops.support.repository.NotificationRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Shared preparation/execution for T17 anomaly confirmation actions (direct or approval). */
@Component
public class OrderAnomalyActionSupport {
    public static final String EXPEDITE = "EXPEDITE_WAREHOUSE";
    public static final String CONTACT = "CONTACT_CUSTOMER";
    public static final String MARK_RISK = "MARK_ORDER_RISK";
    public static final Set<String> ACTIONS = Set.of(EXPEDITE, CONTACT, MARK_RISK);
    private static final Set<String> RISK_LEVELS = Set.of("NONE", "LOW", "MEDIUM", "HIGH");
    private static final Set<String> ALLOWED_EXPEDITE = Set.of(
            "order_id", "anomaly_id", "reason", "expected_order_version", "expected_anomaly_version");
    private static final Set<String> ALLOWED_CONTACT = Set.of(
            "order_id", "anomaly_id", "channel", "content", "content_hash",
            "expected_order_version", "expected_anomaly_version");
    private static final Set<String> ALLOWED_RISK = Set.of(
            "order_id", "anomaly_id", "risk_level", "reason", "expected_version",
            "expected_anomaly_version");

    private final OrderRepository orderRepository;
    private final AnomalyRepository anomalyRepository;
    private final NotificationRepository notificationRepository;
    private final ActionRegistry actionRegistry;
    private final ActionParamsSchemaValidator schemaValidator;
    private final OpsSupport support;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final ApprovalSanitizer sanitizer;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;

    public OrderAnomalyActionSupport(OrderRepository orderRepository,
                                     AnomalyRepository anomalyRepository,
                                     NotificationRepository notificationRepository,
                                     ActionRegistry actionRegistry,
                                     ActionParamsSchemaValidator schemaValidator,
                                     OpsSupport support,
                                     SecurityAuditService securityAuditService,
                                     OutboxEventService outboxEventService,
                                     ApprovalSanitizer sanitizer,
                                     ObjectMapper objectMapper,
                                     JdbcTemplate jdbcTemplate) {
        this.orderRepository = orderRepository;
        this.anomalyRepository = anomalyRepository;
        this.notificationRepository = notificationRepository;
        this.actionRegistry = actionRegistry;
        this.schemaValidator = schemaValidator;
        this.support = support;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.sanitizer = sanitizer;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    public PreparedAction prepare(String storeId, String actorId, String actionType,
                                  JsonNode rawParams, TicketRow directTicket, boolean direct,
                                  LocalDateTime now, String path) {
        if (actionType == null || !ACTIONS.contains(actionType)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "action_type 不合法",
                    Map.of("field", "action_type"));
        }
        if (rawParams == null || !rawParams.isObject()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "params 必须为对象",
                    Map.of("field", "params"));
        }
        checkAllowedKeys(rawParams, actionType);
        ObjectNode candidate = rawParams.deepCopy();
        TicketRow ticket = directTicket;
        if (direct) {
            if (ticket == null) {
                throw new ApiException(ErrorCode.NOT_FOUND, "异常工单不存在");
            }
            if (!storeId.equals(ticket.storeId())) {
                support.crossStore(actorId, ticket.storeId(), "anomaly_belongs_to_other_store", path);
            }
            if ("CLOSED".equals(ticket.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "已关闭异常工单不可执行动作",
                        Map.of("status", "CLOSED"));
            }
            String orderIdRaw = text(candidate, "order_id");
            if (orderIdRaw == null || orderIdRaw.isBlank()) {
                if (ticket.orderId() == null) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "order_id 不能为空",
                            Map.of("field", "params.order_id"));
                }
                candidate.put("order_id", ticket.orderId());
                orderIdRaw = ticket.orderId();
            } else {
                OpsSupport.requireUuid(orderIdRaw, "order_id");
                if (ticket.orderId() != null && !ticket.orderId().equals(orderIdRaw)) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "order_id 与异常工单不一致",
                            Map.of("field", "params.order_id"));
                }
            }
            if (EXPEDITE.equals(actionType) || CONTACT.equals(actionType)) {
                String anomalyIdRaw = text(candidate, "anomaly_id");
                if (anomalyIdRaw != null && !anomalyIdRaw.isBlank()
                        && !ticket.id().equals(anomalyIdRaw)) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "anomaly_id 与路径工单不一致",
                            Map.of("field", "params.anomaly_id"));
                }
                candidate.put("anomaly_id", ticket.id());
                if (CONTACT.equals(actionType)
                        && (text(candidate, "channel") == null || text(candidate, "channel").isBlank())) {
                    candidate.put("channel", "IN_APP");
                }
            } else {
                String anomalyIdRaw = text(candidate, "anomaly_id");
                if (anomalyIdRaw != null && !anomalyIdRaw.isBlank()
                        && !ticket.id().equals(anomalyIdRaw)) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "anomaly_id 与路径工单不一致",
                            Map.of("field", "params.anomaly_id"));
                }
                candidate.remove("anomaly_id");
                candidate.remove("expected_anomaly_version");
            }
        }
        validateAgainstSchema(actionType, candidate, true);
        String orderId = OpsSupport.requireUuid(text(candidate, "order_id"), "order_id");
        OrderRow order = orderRepository.findById(orderId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "订单不存在"));
        if (!storeId.equals(order.storeId())) {
            support.crossStore(actorId, order.storeId(), "order_belongs_to_other_store", path);
        }
        if (direct) {
            String expectedOrderField = MARK_RISK.equals(actionType) ? "expected_version"
                    : "expected_order_version";
            JsonNode expectedOrderNode = candidate.get(expectedOrderField);
            if (expectedOrderNode != null && !expectedOrderNode.isNull()) {
                if (!expectedOrderNode.isIntegralNumber() || expectedOrderNode.asLong() < 0) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, expectedOrderField + " 非法",
                            Map.of("field", "params." + expectedOrderField));
                }
                if (expectedOrderNode.asLong() != order.version()) {
                    throw new ApiException(ErrorCode.VERSION_CONFLICT, "订单版本已变化",
                            Map.of("expected_version", expectedOrderNode.asLong(),
                                    "current_version", order.version()));
                }
            }
            JsonNode expectedAnomalyNode = candidate.get("expected_anomaly_version");
            if (expectedAnomalyNode != null && !expectedAnomalyNode.isNull() && ticket != null) {
                if (!expectedAnomalyNode.isIntegralNumber() || expectedAnomalyNode.asLong() < 0) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR,
                            "expected_anomaly_version 非法",
                            Map.of("field", "params.expected_anomaly_version"));
                }
                if (expectedAnomalyNode.asLong() != ticket.version()) {
                    throw new ApiException(ErrorCode.VERSION_CONFLICT, "异常工单版本已变化",
                            Map.of("expected_version", expectedAnomalyNode.asLong(),
                                    "current_version", ticket.version()));
                }
            }
        }
        String anomalyId = text(candidate, "anomaly_id");
        if (!direct && anomalyId != null && !anomalyId.isBlank()) {
            if (!OpsSupport.isUuid(anomalyId)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "anomaly_id 必须为 UUID",
                        Map.of("field", "params.anomaly_id"));
            }
            ticket = anomalyRepository.findById(anomalyId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "异常工单不存在"));
            if (!storeId.equals(ticket.storeId())) {
                support.crossStore(actorId, ticket.storeId(), "anomaly_belongs_to_other_store",
                        path);
            }
            if (ticket.orderId() != null && !order.id().equals(ticket.orderId())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "异常工单与订单不匹配");
            }
            if ("CLOSED".equals(ticket.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "已关闭异常工单不可执行动作",
                        Map.of("status", "CLOSED"));
            }
        } else if (!direct && (EXPEDITE.equals(actionType) || CONTACT.equals(actionType))) {
            // Tool inputs may omit anomaly_id; bind the latest open anomaly for this order if any.
            ticket = anomalyRepository.findLatestOpenByOrder(storeId, order.id()).orElse(null);
        }
        ObjectNode effective = objectMapper.createObjectNode();
        effective.put("order_id", order.id());
        String summary;
        if (EXPEDITE.equals(actionType)) {
            String reason = requireText(candidate, "reason", 512);
            if (ticket != null) {
                effective.put("anomaly_id", ticket.id());
            }
            effective.put("reason", reason);
            effective.put("expected_order_version", order.version());
            if (ticket != null) {
                effective.put("expected_anomaly_version", ticket.version());
            }
            summary = "催仓订单 " + order.id();
        } else if (CONTACT.equals(actionType)) {
            String channel = requireText(candidate, "channel", 32);
            String content = requireContent(candidate.get("content"));
            if (ticket != null) {
                effective.put("anomaly_id", ticket.id());
            }
            effective.put("channel", channel);
            effective.put("content", content);
            effective.put("content_hash", contentHash(content));
            effective.put("expected_order_version", order.version());
            if (ticket != null) {
                effective.put("expected_anomaly_version", ticket.version());
            }
            summary = "联系客户 " + order.id();
        } else {
            String riskLevel = text(candidate, "risk_level");
            if (riskLevel == null || !RISK_LEVELS.contains(riskLevel)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "risk_level 不合法",
                        Map.of("field", "params.risk_level"));
            }
            String reason = requireText(candidate, "reason", 512);
            effective.put("risk_level", riskLevel);
            effective.put("reason", reason);
            effective.put("expected_version", order.version());
            summary = "标记订单风险 " + order.id();
        }
        validateAgainstSchema(actionType, effective, false);
        return new PreparedAction(actionType, effective, order, ticket, summary);
    }

    public void validateEffective(String storeId, String actorId, String actionType,
                                  JsonNode params, Long expectedBizVersion) {
        Effective effective = parseEffective(actionType, params);
        OrderRow order = orderRepository.findById(effective.orderId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "订单不存在"));
        if (!storeId.equals(order.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "订单不属于当前店铺");
        }
        if (order.version() != effective.expectedOrderVersion()
                || (expectedBizVersion != null && order.version() != expectedBizVersion)) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "订单版本已变化");
        }
        if (CONTACT.equals(actionType) && !contentHash(effective.content()).equals(effective.contentHash())) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false,
                    "联系内容与参数哈希不一致");
        }
        if (effective.anomalyId() != null) {
            TicketRow ticket = anomalyRepository.findById(effective.anomalyId()).orElseThrow(() ->
                    new ActionExecutionException("STATE_CONFLICT", false, "异常工单不存在"));
            if (!storeId.equals(ticket.storeId())) {
                throw new ActionExecutionException("STATE_CONFLICT", false, "异常工单不属于当前店铺");
            }
            if ("CLOSED".equals(ticket.status())) {
                throw new ActionExecutionException("STATE_CONFLICT", false, "异常工单已关闭");
            }
            if (ticket.orderId() != null && !order.id().equals(ticket.orderId())) {
                throw new ActionExecutionException("STATE_CONFLICT", false, "异常工单与订单不匹配");
            }
            if (effective.expectedAnomalyVersion() != null
                    && ticket.version() != effective.expectedAnomalyVersion()) {
                throw new ActionExecutionException("VERSION_CONFLICT", false, "异常工单版本已变化");
            }
        }
    }

    public ExecutedAction execute(String storeId, String actorUserId, String requesterUserId,
                                  String actionType, JsonNode params, String approvalId,
                                  String source, String directTicketId, LocalDateTime now) {
        Effective effective = parseEffective(actionType, params);
        OrderRow lockedOrder = orderRepository.findByIdForUpdate(effective.orderId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "订单不存在"));
        if (!storeId.equals(lockedOrder.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "订单不属于当前店铺");
        }
        if (lockedOrder.version() != effective.expectedOrderVersion()) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "订单版本已变化");
        }
        String ticketId = effective.anomalyId() != null ? effective.anomalyId() : directTicketId;
        TicketRow ticket = null;
        if (ticketId != null) {
            ticket = anomalyRepository.findByIdForUpdate(ticketId).orElseThrow(() ->
                    new ActionExecutionException("STATE_CONFLICT", false, "异常工单不存在"));
            if (!storeId.equals(ticket.storeId()) || "CLOSED".equals(ticket.status())) {
                throw new ActionExecutionException("STATE_CONFLICT", false, "异常工单不可用");
            }
            if (ticket.orderId() != null && !lockedOrder.id().equals(ticket.orderId())) {
                throw new ActionExecutionException("STATE_CONFLICT", false, "异常工单与订单不匹配");
            }
            if (effective.expectedAnomalyVersion() != null
                    && ticket.version() != effective.expectedAnomalyVersion()) {
                throw new ActionExecutionException("VERSION_CONFLICT", false, "异常工单版本已变化");
            }
        } else if (MARK_RISK.equals(actionType)) {
            ticket = anomalyRepository.findLatestOpenByOrder(storeId, lockedOrder.id()).orElse(null);
            if (ticket != null) {
                ticket = anomalyRepository.findByIdForUpdate(ticket.id()).orElse(ticket);
            }
        }
        ObjectNode result = objectMapper.createObjectNode();
        if (EXPEDITE.equals(actionType)) {
            String reason = sanitizer.sanitizeText(effective.reason(), 512);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("order_id", lockedOrder.id());
            if (ticket != null) {
                payload.put("anomaly_id", ticket.id());
            }
            payload.put("reason", reason);
            if (approvalId != null) {
                payload.put("approval_id", approvalId);
            }
            String notificationId = UuidV7.nextString();
            notificationRepository.insert(notificationId, storeId, null, "STORE_OPS",
                    "EXPEDITE_WAREHOUSE", "内部催仓通知",
                    "订单 " + lockedOrder.id() + " 需要催仓处理", toJson(payload), "CREATED",
                    null, now);
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("notification_id", notificationId);
            after.put("order_id", lockedOrder.id());
            after.put("anomaly_id", ticket == null ? null : ticket.id());
            after.put("reason", reason);
            after.put("approval_id", approvalId);
            securityAuditService.recordStore(storeId, "USER", actorUserId, source, "ORDER",
                    lockedOrder.id(), "EXPEDITE_WAREHOUSE_EXECUTED", null, after);
            result.put("notification_id", notificationId);
            result.put("order_id", lockedOrder.id());
            result.put("notification_type", "EXPEDITE_WAREHOUSE");
            result.put("status", "CREATED");
            if (ticket != null) {
                result.put("anomaly_id", ticket.id());
            }
        } else if (CONTACT.equals(actionType)) {
            if (!contentHash(effective.content()).equals(effective.contentHash())) {
                throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false,
                        "联系内容与参数哈希不一致");
            }
            String safeContent = sanitizer.sanitizeText(effective.content(), 5000);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("order_id", lockedOrder.id());
            if (ticket != null) {
                payload.put("anomaly_id", ticket.id());
            }
            payload.put("channel", effective.channel());
            if (approvalId != null) {
                payload.put("approval_id", approvalId);
            }
            String notificationId = UuidV7.nextString();
            notificationRepository.insert(notificationId, storeId, lockedOrder.userId(), "USER",
                    "CUSTOMER_CONTACT", "平台联系通知", safeContent, toJson(payload), "CREATED",
                    null, now);
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("notification_id", notificationId);
            after.put("order_id", lockedOrder.id());
            after.put("anomaly_id", ticket == null ? null : ticket.id());
            after.put("channel", effective.channel());
            after.put("approval_id", approvalId);
            securityAuditService.recordStore(storeId, "USER", actorUserId, source, "ORDER",
                    lockedOrder.id(), "CONTACT_CUSTOMER_EXECUTED", null, after);
            result.put("notification_id", notificationId);
            result.put("order_id", lockedOrder.id());
            result.put("notification_type", "CUSTOMER_CONTACT");
            result.put("channel", effective.channel());
            result.put("status", "CREATED");
            if (ticket != null) {
                result.put("anomaly_id", ticket.id());
            }
        } else {
            String safeReason = sanitizer.sanitizeText(effective.reason(), 512);
            int updated = jdbcTemplate.update(
                    "UPDATE orders SET risk_level = ?, version = version + 1, updated_at = ? "
                            + "WHERE id = ? AND version = ?",
                    effective.riskLevel(), Timestamp.valueOf(now), lockedOrder.id(),
                    lockedOrder.version());
            if (updated != 1) {
                throw new ActionExecutionException("VERSION_CONFLICT", false, "订单版本并发冲突");
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("risk_level", lockedOrder.riskLevel());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("order_id", lockedOrder.id());
            after.put("risk_level", effective.riskLevel());
            after.put("reason", safeReason);
            after.put("version", lockedOrder.version() + 1);
            after.put("approval_id", approvalId);
            after.put("anomaly_id", ticket == null ? null : ticket.id());
            securityAuditService.recordStore(storeId, "USER", actorUserId, source, "ORDER",
                    lockedOrder.id(), "ORDER_RISK_MARKED", before, after);
            result.put("order_id", lockedOrder.id());
            result.put("risk_level", effective.riskLevel());
            result.put("version", lockedOrder.version() + 1);
            if (ticket != null) {
                result.put("anomaly_id", ticket.id());
            }
        }
        AnomalyActionResponse actionResponse = null;
        if (ticket != null) {
            String actionId = UuidV7.nextString();
            String paramsJson = toJson(effectiveParamsNode(actionType, effective));
            String resultJson = toJson(result);
            anomalyRepository.insertAction(actionId, ticket.id(), storeId, actionType, paramsJson,
                    "EXECUTED", approvalId, resultJson,
                    requesterUserId != null ? requesterUserId : actorUserId, now, now);
            Map<String, Object> afterAction = new LinkedHashMap<>();
            afterAction.put("action_id", actionId);
            afterAction.put("anomaly_ticket_id", ticket.id());
            afterAction.put("action_type", actionType);
            afterAction.put("status", "EXECUTED");
            afterAction.put("order_id", lockedOrder.id());
            afterAction.put("approval_id", approvalId);
            securityAuditService.recordStore(storeId, "USER", actorUserId, source,
                    "ANOMALY_TICKET", ticket.id(), "ANOMALY_ACTION_EXECUTED", null, afterAction);
            Map<String, Object> outboxPayload = new LinkedHashMap<>();
            outboxPayload.put("anomaly_ticket_id", ticket.id());
            outboxPayload.put("action_type", actionType);
            outboxPayload.put("status", "EXECUTED");
            outboxPayload.put("approval_id", approvalId);
            outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                    "anomaly.action.executed", storeId, "ANOMALY_ACTION", actionId, 1L,
                    outboxPayload, null));
            ActionRow row = anomalyRepository.findActionById(actionId).orElseThrow();
            actionResponse = toActionResponse(row);
        }
        return new ExecutedAction(new ActionExecutionResult(result), actionResponse);
    }

    public ActionRow executeForDirect(String storeId, String actorUserId, TicketRow ticket,
                                      String actionType, JsonNode rawParams, LocalDateTime now) {
        if ("CLOSED".equals(ticket.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "已关闭异常工单不可执行动作",
                    Map.of("status", "CLOSED"));
        }
        PreparedAction prepared = prepare(storeId, actorUserId, actionType, rawParams, ticket, true,
                now, "/api/ops/order-anomalies/" + ticket.id() + "/actions");
        validateEffective(storeId, actorUserId, actionType, prepared.effectiveParams(),
                prepared.order().version());
        ExecutedAction executed = execute(storeId, actorUserId, actorUserId, actionType,
                prepared.effectiveParams(), null, OpsSupport.SOURCE_OPS_API, ticket.id(), now);
        if (executed.action() == null) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "异常动作记录失败");
        }
        return anomalyRepository.findActionById(executed.action().id()).orElseThrow();
    }

    public static AnomalyActionResponse toActionResponse(ActionRow row) {
        return new AnomalyActionResponse(row.id(), row.ticketId(), row.storeId(), row.actionType(),
                parseJson(row.paramsJson()), row.status(), row.approvalId(),
                parseJson(row.resultJson()), row.executedAt());
    }

    private static JsonNode parseJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return MAPPER.readTree(json);
        } catch (Exception ex) {
            return null;
        }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ObjectNode effectiveParamsNode(String actionType, Effective e) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("order_id", e.orderId());
        if (e.anomalyId() != null) {
            node.put("anomaly_id", e.anomalyId());
        }
        if (EXPEDITE.equals(actionType)) {
            node.put("reason", e.reason());
            node.put("expected_order_version", e.expectedOrderVersion());
            if (e.expectedAnomalyVersion() != null) {
                node.put("expected_anomaly_version", e.expectedAnomalyVersion());
            }
        } else if (CONTACT.equals(actionType)) {
            node.put("channel", e.channel());
            node.put("content", e.content());
            node.put("content_hash", e.contentHash());
            node.put("expected_order_version", e.expectedOrderVersion());
            if (e.expectedAnomalyVersion() != null) {
                node.put("expected_anomaly_version", e.expectedAnomalyVersion());
            }
        } else {
            node.put("order_id", e.orderId());
            // MARK_ORDER_RISK params schema excludes anomaly_id
            node.put("risk_level", e.riskLevel());
            node.put("reason", e.reason());
            node.put("expected_version", e.expectedOrderVersion());
        }
        return node;
    }

    private Effective parseEffective(String actionType, JsonNode params) {
        if (params == null || !params.isObject()) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "动作参数非法");
        }
        String orderId = text(params, "order_id");
        if (orderId == null || !OpsSupport.isUuid(orderId)) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "order_id 非法");
        }
        String anomalyId = text(params, "anomaly_id");
        if (anomalyId != null && !OpsSupport.isUuid(anomalyId)) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "anomaly_id 非法");
        }
        Long expectedAnomalyVersion = null;
        JsonNode anomalyVersionNode = params.get("expected_anomaly_version");
        if (anomalyVersionNode != null && !anomalyVersionNode.isNull()) {
            if (!anomalyVersionNode.isIntegralNumber() || anomalyVersionNode.asLong() < 0) {
                throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false,
                        "expected_anomaly_version 非法");
            }
            expectedAnomalyVersion = anomalyVersionNode.asLong();
        }
        if (EXPEDITE.equals(actionType)) {
            String reason = text(params, "reason");
            long expectedOrder = requireLong(params, "expected_order_version");
            return new Effective(orderId, anomalyId, reason, null, null, null, null,
                    expectedOrder, expectedAnomalyVersion, null);
        }
        if (CONTACT.equals(actionType)) {
            return new Effective(orderId, anomalyId, null, text(params, "channel"),
                    text(params, "content"), text(params, "content_hash"), null,
                    requireLong(params, "expected_order_version"), expectedAnomalyVersion, null);
        }
        return new Effective(orderId, null, text(params, "reason"), null, null, null,
                text(params, "risk_level"), requireLong(params, "expected_version"), null, null);
    }

    private static long requireLong(JsonNode params, String field) {
        JsonNode node = params.get(field);
        if (node == null || !node.isIntegralNumber() || node.asLong() < 0) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, field + " 非法");
        }
        return node.asLong();
    }

    private void validateAgainstSchema(String actionType, JsonNode params, boolean allowInjected) {
        ActionRegistry.ActionDef def = actionRegistry.find(actionType).orElseThrow(() ->
                new ApiException(ErrorCode.INTERNAL_ERROR, "动作未注册"));
        Set<String> skip = allowInjected ? Set.copyOf(def.prehookInjectedFields()) : Set.of();
        schemaValidator.validateOrThrow(def.paramsSchema(), params, skip, "params");
    }

    private static void checkAllowedKeys(JsonNode params, String actionType) {
        Set<String> allowed = EXPEDITE.equals(actionType) ? ALLOWED_EXPEDITE
                : CONTACT.equals(actionType) ? ALLOWED_CONTACT : ALLOWED_RISK;
        Iterator<String> names = params.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            if (!allowed.contains(name)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "不支持的参数: " + name,
                        Map.of("field", "params." + name));
            }
        }
    }

    private static String text(JsonNode params, String field) {
        if (params == null || !params.has(field) || !params.get(field).isTextual()) {
            return null;
        }
        String value = params.get(field).asText();
        return value.isBlank() ? null : value;
    }

    private static String requireText(JsonNode params, String field, int maxLength) {
        String value = text(params, field);
        if (value == null || value.trim().isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 不能为空",
                    Map.of("field", "params." + field));
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, field + " 长度超限",
                    Map.of("field", "params." + field));
        }
        return trimmed;
    }

    private static String requireContent(JsonNode contentNode) {
        if (contentNode == null || !contentNode.isTextual()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "content 不能为空",
                    Map.of("field", "params.content"));
        }
        String content = contentNode.asText().trim();
        if (content.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "content 不能为空",
                    Map.of("field", "params.content"));
        }
        if (content.length() > 5000) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "content 长度超限",
                    Map.of("field", "params.content"));
        }
        return content;
    }

    private static String contentHash(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(
                    (content == null ? "" : content).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Failed to serialize anomaly action JSON");
        }
    }

    public record PreparedAction(String actionType, JsonNode effectiveParams, OrderRow order,
                                 TicketRow ticket, String summary) {
    }

    public record ExecutedAction(ActionExecutionResult executionResult,
                                 AnomalyActionResponse action) {
    }

    private record Effective(String orderId, String anomalyId, String reason, String channel,
                             String content, String contentHash, String riskLevel,
                             long expectedOrderVersion, Long expectedAnomalyVersion,
                             String ignored) {
    }
}
