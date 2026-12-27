package com.shopops.support.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.service.ApprovalSanitizer;
import com.shopops.authz.StoreRole;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.common.json.JsonCanonicalizer;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.store.repository.StoreMemberRepository;
import com.shopops.support.dto.OpsSupportMessageRequest;
import com.shopops.support.dto.SupportAssignRequest;
import com.shopops.support.dto.SupportMessageResponse;
import com.shopops.support.dto.SupportReasonRequest;
import com.shopops.support.dto.SupportTicketResponse;
import com.shopops.support.repository.SupportMessageRepository;
import com.shopops.support.repository.SupportRows.MessageRow;
import com.shopops.support.repository.SupportRows.TicketRow;
import com.shopops.support.repository.SupportTicketRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** T16 ops support ticket management: staff replies, assign, transfer, resolve, close. */
@Service
public class OpsSupportTicketService {
    private static final List<StoreRole> STAFF_ROLES = List.of(
            StoreRole.STORE_ADMIN, StoreRole.OPS, StoreRole.CS);
    private static final List<StoreRole> ALL_OPS_ROLES = List.of(
            StoreRole.STORE_ADMIN, StoreRole.OPS, StoreRole.CS, StoreRole.APPROVER);
    private static final Set<String> RESOLVE_ALLOWED = Set.of(
            "OPEN", "PROCESSING", "WAITING_USER", "MANUAL");

    private final SupportTicketRepository ticketRepository;
    private final SupportMessageRepository messageRepository;
    private final StoreMemberRepository memberRepository;
    private final SupportViewMapper viewMapper;
    private final OpsSupport support;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final ApprovalSanitizer sanitizer;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public OpsSupportTicketService(SupportTicketRepository ticketRepository,
                                   SupportMessageRepository messageRepository,
                                   StoreMemberRepository memberRepository,
                                   SupportViewMapper viewMapper,
                                   OpsSupport support,
                                   HttpIdempotencyCoordinator idempotencyCoordinator,
                                   SecurityAuditService securityAuditService,
                                   OutboxEventService outboxEventService,
                                   ApprovalSanitizer sanitizer,
                                   ObjectMapper objectMapper,
                                   PlatformTransactionManager transactionManager) {
        this.ticketRepository = ticketRepository;
        this.messageRepository = messageRepository;
        this.memberRepository = memberRepository;
        this.viewMapper = viewMapper;
        this.support = support;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.sanitizer = sanitizer;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public PageResult<SupportTicketResponse> list(String userId, String storeId, String statusRaw,
                                                  String priorityRaw, String intentRaw,
                                                  Integer page, Integer pageSize, String sort) {
        support.requireRead(userId, storeId);
        String status = OpsSupport.validateEnum(statusRaw, "status",
                SupportConstants.TICKET_STATUSES, true);
        String priority = OpsSupport.validateEnum(priorityRaw, "priority",
                SupportConstants.PRIORITIES, true);
        String intent = OpsSupport.validateEnum(intentRaw, "intent", SupportConstants.INTENTS, true);
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        String sortValue = OpsSupport.validateSort(sort);
        long total = ticketRepository.count(storeId, null, status, priority, intent);
        List<SupportTicketResponse> items = ticketRepository
                .list(storeId, null, status, priority, intent, sortValue, query.pageSize(),
                        query.offset()).stream()
                .map(this::ticketResponse)
                .toList();
        return PageResult.of(items, total, query);
    }

    public SupportTicketResponse detail(String userId, String storeId, String ticketId) {
        support.requireRead(userId, storeId);
        TicketRow ticket = requireTicketSnapshot(userId, storeId, ticketId,
                "/api/ops/support/tickets/" + ticketId);
        return ticketResponse(ticket);
    }

    public SupportMessageResponse sendMessage(String userId, String storeId, String ticketId,
                                              String idempotencyKey,
                                              OpsSupportMessageRequest request) {
        support.requireAnyRole(userId, storeId, STAFF_ROLES);
        OpsSupport.requireUuidPath(ticketId, "工单不存在");
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        String content = SupportTicketService.requireContent(request.content());
        String citationsJson = validateCitations(request.citations());
        requireTicketSnapshot(userId, storeId, ticketId,
                "/api/ops/support/tickets/" + ticketId + "/messages");
        String scope = "POST:/api/ops/support/tickets/" + ticketId + "/messages:" + userId;
        String hash = messageHash(content, citationsJson);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(storeId, scope,
                idempotencyKey, hash, "SUPPORT_MESSAGE");
        if (claim.replay()) {
            return parseMessageReplay(claim.responseBodyJson());
        }
        try {
            SupportMessageResponse response = transactionTemplate.execute(tx ->
                    sendMessageInTx(userId, storeId, ticketId, content, citationsJson, scope,
                            idempotencyKey));
            if (response == null) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR, "消息发送失败");
            }
            return response;
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private SupportMessageResponse sendMessageInTx(String userId, String storeId, String ticketId,
                                                   String content, String citationsJson,
                                                   String scope, String idempotencyKey) {
        TicketRow ticket = ticketRepository.findByIdForUpdate(ticketId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "工单不存在"));
        if (!storeId.equals(ticket.storeId())) {
            support.crossStore(userId, ticket.storeId(), "ticket_belongs_to_other_store",
                    "/api/ops/support/tickets/" + ticketId + "/messages");
        }
        if ("CLOSED".equals(ticket.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "工单已关闭，不能发送消息",
                    Map.of("status", "CLOSED"));
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String messageId = UuidV7.nextString();
        messageRepository.insert(messageId, ticketId, storeId, "STAFF", userId, content,
                citationsJson, "SENT", null, now, now);
        int updated = ticketRepository.updateStatus(ticket.id(), ticket.version(), "WAITING_USER",
                null, now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.VERSION_CONFLICT, "工单版本并发冲突");
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", ticket.status());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("ticket_id", ticket.id());
        after.put("status", "WAITING_USER");
        after.put("message_id", messageId);
        after.put("sender_type", "STAFF");
        after.put("content_length", content.length());
        securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                "SUPPORT_TICKET", ticket.id(), "SUPPORT_MESSAGE_SENT", before, after);
        emitMessageSent(storeId, ticket.id(), messageId, "STAFF");
        emitTicketUpdated(storeId, ticket.id(), "WAITING_USER", ticket.version() + 1);
        SupportMessageResponse response = viewMapper.toMessage(messageRepository.findById(messageId)
                .orElseThrow());
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 201, response,
                "SUPPORT_MESSAGE", messageId);
        return response;
    }

    /** Direct low-risk write used by the Agent draft_customer_reply tool: writes DRAFT only. */
    public SupportMessageResponse draftReply(String userId, String storeId, String ticketId,
                                             String rawContent, JsonNode citations, String runId,
                                             String source) {
        OpsSupport.requireUuidPath(ticketId, "工单不存在");
        String content = SupportTicketService.requireContent(rawContent);
        String citationsJson = validateCitations(citations);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String effectiveSource = source == null || source.isBlank()
                ? OpsSupport.SOURCE_OPS_API : source;
        return transactionTemplate.execute(tx -> {
            TicketRow ticket = ticketRepository.findByIdForUpdate(ticketId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "工单不存在"));
            if (!storeId.equals(ticket.storeId())) {
                support.crossStore(userId, ticket.storeId(), "ticket_belongs_to_other_store",
                        "/api/internal/tools/invoke");
            }
            if ("CLOSED".equals(ticket.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "工单已关闭，不能创建回复草稿",
                        Map.of("status", "CLOSED"));
            }
            String messageId = UuidV7.nextString();
            messageRepository.insert(messageId, ticket.id(), storeId, "AGENT", userId, content,
                    citationsJson, "DRAFT", runId, null, now);
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("ticket_id", ticket.id());
            after.put("message_id", messageId);
            after.put("sender_type", "AGENT");
            after.put("status", "DRAFT");
            after.put("content_length", content.length());
            after.put("citations_count", citations == null || citations.isNull()
                    ? 0 : citations.size());
            if (runId != null) {
                after.put("run_id", runId);
            }
            securityAuditService.recordStoreWithRun(storeId, "USER", userId, effectiveSource,
                    "SUPPORT_TICKET", ticket.id(), "SUPPORT_DRAFT_CREATED", null, after, null,
                    runId);
            return viewMapper.toMessage(messageRepository.findById(messageId)
                    .orElseThrow(() -> new ApiException(ErrorCode.INTERNAL_ERROR,
                            "回复草稿创建失败")));
        });
    }

    public SupportTicketResponse assign(String userId, String storeId, String ticketId,
                                        SupportAssignRequest request) {
        support.requireAnyRole(userId, storeId, STAFF_ROLES);
        OpsSupport.requireUuidPath(ticketId, "工单不存在");
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        String assigneeId = OpsSupport.requireUuid(request.assigneeId(), "assignee_id");
        if (memberRepository.findActiveMembership(assigneeId, storeId).isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "assignee_id 必须是本店 active 成员",
                    Map.of("field", "assignee_id"));
        }
        requireTicketSnapshot(userId, storeId, ticketId, "/api/ops/support/tickets/" + ticketId + "/assign");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        TicketRow updated = transactionTemplate.execute(tx -> {
            TicketRow ticket = ticketRepository.findByIdForUpdate(ticketId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "工单不存在"));
            if (!storeId.equals(ticket.storeId())) {
                support.crossStore(userId, ticket.storeId(), "ticket_belongs_to_other_store",
                        "/api/ops/support/tickets/" + ticketId + "/assign");
            }
            if ("CLOSED".equals(ticket.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "已关闭工单不可分配",
                        Map.of("status", "CLOSED"));
            }
            int count = ticketRepository.updateAssignee(ticket.id(), ticket.version(), assigneeId,
                    now);
            if (count != 1) {
                throw new ApiException(ErrorCode.VERSION_CONFLICT, "工单版本并发冲突");
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("assignee_id", ticket.assigneeId());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("ticket_id", ticket.id());
            after.put("assignee_id", assigneeId);
            after.put("version", ticket.version() + 1);
            securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                    "SUPPORT_TICKET", ticket.id(), "SUPPORT_TICKET_ASSIGNED", before, after);
            emitTicketUpdated(storeId, ticket.id(), ticket.status(), ticket.version() + 1);
            return ticketRepository.findById(ticket.id()).orElse(ticket);
        });
        return ticketResponse(updated);
    }

    public SupportTicketResponse transfer(String userId, String storeId, String ticketId,
                                          SupportReasonRequest request) {
        support.requireAnyRole(userId, storeId, STAFF_ROLES);
        OpsSupport.requireUuidPath(ticketId, "工单不存在");
        String reason = requireReason(request == null ? null : request.reason(), true);
        requireTicketSnapshot(userId, storeId, ticketId, "/api/ops/support/tickets/" + ticketId + "/transfer");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        TicketRow updated = transactionTemplate.execute(tx -> {
            TicketRow ticket = ticketRepository.findByIdForUpdate(ticketId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "工单不存在"));
            if (!storeId.equals(ticket.storeId())) {
                support.crossStore(userId, ticket.storeId(), "ticket_belongs_to_other_store",
                        "/api/ops/support/tickets/" + ticketId + "/transfer");
            }
            if ("CLOSED".equals(ticket.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "已关闭工单不可转人工",
                        Map.of("status", "CLOSED"));
            }
            int count = ticketRepository.updateStatus(ticket.id(), ticket.version(), "MANUAL",
                    null, now);
            if (count != 1) {
                throw new ApiException(ErrorCode.VERSION_CONFLICT, "工单版本并发冲突");
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", ticket.status());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("ticket_id", ticket.id());
            after.put("status", "MANUAL");
            after.put("reason", sanitizer.sanitizeText(reason, 512));
            securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                    "SUPPORT_TICKET", ticket.id(), "SUPPORT_TICKET_TRANSFERRED", before, after);
            emitTicketUpdated(storeId, ticket.id(), "MANUAL", ticket.version() + 1);
            return ticketRepository.findById(ticket.id()).orElse(ticket);
        });
        return ticketResponse(updated);
    }

    public SupportTicketResponse resolve(String userId, String storeId, String ticketId,
                                         SupportReasonRequest request) {
        support.requireAnyRole(userId, storeId, ALL_OPS_ROLES);
        OpsSupport.requireUuidPath(ticketId, "工单不存在");
        String reason = request == null || request.reason() == null || request.reason().isBlank()
                ? null : OpsSupport.truncate(request.reason().trim(), 512);
        requireTicketSnapshot(userId, storeId, ticketId, "/api/ops/support/tickets/" + ticketId + "/resolve");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        TicketRow updated = transactionTemplate.execute(tx -> {
            TicketRow ticket = ticketRepository.findByIdForUpdate(ticketId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "工单不存在"));
            if (!storeId.equals(ticket.storeId())) {
                support.crossStore(userId, ticket.storeId(), "ticket_belongs_to_other_store",
                        "/api/ops/support/tickets/" + ticketId + "/resolve");
            }
            if ("CLOSED".equals(ticket.status()) || "RESOLVED".equals(ticket.status())) {
                return ticket;
            }
            if (!RESOLVE_ALLOWED.contains(ticket.status())) {
                throw new ApiException(ErrorCode.STATE_CONFLICT, "当前工单状态不可解决",
                        Map.of("status", ticket.status()));
            }
            int count = ticketRepository.updateStatus(ticket.id(), ticket.version(), "RESOLVED",
                    null, now);
            if (count != 1) {
                throw new ApiException(ErrorCode.VERSION_CONFLICT, "工单版本并发冲突");
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", ticket.status());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("ticket_id", ticket.id());
            after.put("status", "RESOLVED");
            if (reason != null) {
                after.put("reason", sanitizer.sanitizeText(reason, 512));
            }
            securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                    "SUPPORT_TICKET", ticket.id(), "SUPPORT_TICKET_RESOLVED", before, after);
            emitTicketUpdated(storeId, ticket.id(), "RESOLVED", ticket.version() + 1);
            return ticketRepository.findById(ticket.id()).orElse(ticket);
        });
        return ticketResponse(updated);
    }

    public SupportTicketResponse close(String userId, String storeId, String ticketId,
                                       SupportReasonRequest request) {
        support.requireAnyRole(userId, storeId, ALL_OPS_ROLES);
        OpsSupport.requireUuidPath(ticketId, "工单不存在");
        String reason = requireReason(request == null ? null : request.reason(), true);
        requireTicketSnapshot(userId, storeId, ticketId, "/api/ops/support/tickets/" + ticketId + "/close");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        TicketRow updated = transactionTemplate.execute(tx -> {
            TicketRow ticket = ticketRepository.findByIdForUpdate(ticketId).orElseThrow(() ->
                    new ApiException(ErrorCode.NOT_FOUND, "工单不存在"));
            if (!storeId.equals(ticket.storeId())) {
                support.crossStore(userId, ticket.storeId(), "ticket_belongs_to_other_store",
                        "/api/ops/support/tickets/" + ticketId + "/close");
            }
            if ("CLOSED".equals(ticket.status())) {
                return ticket;
            }
            int count = ticketRepository.updateStatus(ticket.id(), ticket.version(), "CLOSED",
                    now, now);
            if (count != 1) {
                throw new ApiException(ErrorCode.VERSION_CONFLICT, "工单版本并发冲突");
            }
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", ticket.status());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("ticket_id", ticket.id());
            after.put("status", "CLOSED");
            after.put("reason", sanitizer.sanitizeText(reason, 512));
            securityAuditService.recordStore(storeId, "USER", userId, OpsSupport.SOURCE_OPS_API,
                    "SUPPORT_TICKET", ticket.id(), "SUPPORT_TICKET_CLOSED", before, after);
            emitTicketUpdated(storeId, ticket.id(), "CLOSED", ticket.version() + 1);
            return ticketRepository.findById(ticket.id()).orElse(ticket);
        });
        return ticketResponse(updated);
    }

    private TicketRow requireTicketSnapshot(String userId, String storeId, String ticketId,
                                            String path) {
        OpsSupport.requireUuidPath(ticketId, "工单不存在");
        TicketRow ticket = ticketRepository.findById(ticketId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "工单不存在"));
        if (!storeId.equals(ticket.storeId())) {
            support.crossStore(userId, ticket.storeId(), "ticket_belongs_to_other_store", path);
        }
        return ticket;
    }

    private SupportTicketResponse ticketResponse(TicketRow row) {
        return viewMapper.toTicket(row, messageRepository.listByTicket(row.id()));
    }

    private String validateCitations(JsonNode citations) {
        if (citations == null || citations.isNull()) {
            return null;
        }
        if (!citations.isArray()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "citations 必须为数组",
                    Map.of("field", "citations"));
        }
        for (JsonNode item : citations) {
            if (!item.isObject()) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "citations 元素必须为对象",
                        Map.of("field", "citations"));
            }
        }
        return viewMapper.jsonString(citations);
    }

    private String messageHash(String content, String citationsJson) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("content", content);
        if (citationsJson == null) {
            node.putNull("citations");
        } else {
            try {
                node.set("citations", objectMapper.readTree(citationsJson));
            } catch (Exception ex) {
                node.put("citations", citationsJson);
            }
        }
        return JsonCanonicalizer.sha256Hex(node);
    }

    private SupportMessageResponse parseMessageReplay(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "Stored idempotent response is empty");
        }
        try {
            return objectMapper.readValue(bodyJson, SupportMessageResponse.class);
        } catch (Exception ex) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR,
                    "Failed to read stored support message response");
        }
    }

    private static String requireReason(String raw, boolean required) {
        if (raw == null || raw.trim().isEmpty()) {
            if (required) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "reason 不能为空",
                        Map.of("field", "reason"));
            }
            return null;
        }
        String reason = raw.trim();
        if (reason.length() > 512) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "reason 长度不能超过 512",
                    Map.of("field", "reason"));
        }
        return reason;
    }

    private void emitTicketUpdated(String storeId, String ticketId, String status, long version) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ticket_id", ticketId);
        payload.put("status", status);
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "support.ticket.updated", storeId, "SUPPORT_TICKET", ticketId, version, payload,
                null));
    }

    private void emitMessageSent(String storeId, String ticketId, String messageId,
                                 String senderType) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ticket_id", ticketId);
        payload.put("message_id", messageId);
        payload.put("sender_type", senderType);
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "support.message.sent", storeId, "SUPPORT_MESSAGE", messageId, 1L, payload, null));
    }
}
