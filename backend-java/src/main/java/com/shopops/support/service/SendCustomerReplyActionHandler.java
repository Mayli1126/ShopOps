package com.shopops.support.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.approval.service.ApprovalSanitizer;
import com.shopops.approval.spi.ActionDecisionContext;
import com.shopops.approval.spi.ActionExecutionException;
import com.shopops.approval.spi.ActionExecutionContext;
import com.shopops.approval.spi.ActionExecutionResult;
import com.shopops.approval.spi.ActionHandler;
import com.shopops.approval.spi.ActionPreHookContext;
import com.shopops.approval.spi.PreHookResult;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.support.OpsSupport;
import com.shopops.support.repository.SupportMessageRepository;
import com.shopops.support.repository.SupportRows.MessageRow;
import com.shopops.support.repository.SupportRows.TicketRow;
import com.shopops.support.repository.SupportTicketRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/** T16 SEND_CUSTOMER_REPLY (CONFIRMATION): DRAFT remains until confirmation, then SENT + WAITING_USER. */
@Component
@ConditionalOnProperty(prefix = "shopops.test", name = "mock-action-handlers",
        havingValue = "false", matchIfMissing = true)
public class SendCustomerReplyActionHandler implements ActionHandler {
    private final SupportTicketRepository ticketRepository;
    private final SupportMessageRepository messageRepository;
    private final OpsSupport support;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final ApprovalSanitizer sanitizer;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    public SendCustomerReplyActionHandler(SupportTicketRepository ticketRepository,
                                          SupportMessageRepository messageRepository,
                                          OpsSupport support,
                                          SecurityAuditService securityAuditService,
                                          OutboxEventService outboxEventService,
                                          ApprovalSanitizer sanitizer,
                                          com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        this.ticketRepository = ticketRepository;
        this.messageRepository = messageRepository;
        this.support = support;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.sanitizer = sanitizer;
        this.objectMapper = objectMapper;
    }

    @Override
    public String actionType() {
        return "SEND_CUSTOMER_REPLY";
    }

    @Override
    public PreHookResult preHook(ActionPreHookContext ctx) {
        RawIds ids = parseRaw(ctx.rawParams());
        TicketRow ticket = ticketRepository.findById(ids.ticketId()).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "工单不存在"));
        if (!ctx.storeId().equals(ticket.storeId())) {
            support.crossStore(ctx.requesterUserId(), ticket.storeId(), "ticket_belongs_to_other_store",
                    "/api/ops/actions");
        }
        if ("CLOSED".equals(ticket.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "工单已关闭，不能发送回复",
                    Map.of("status", "CLOSED"));
        }
        MessageRow message = messageRepository.findById(ids.messageId()).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "消息不存在"));
        if (!ticket.id().equals(message.ticketId()) || !ctx.storeId().equals(message.storeId())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "消息不属于当前工单");
        }
        if (!"DRAFT".equals(message.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "仅 DRAFT 消息可发起发送确认",
                    Map.of("status", message.status()));
        }
        if ("USER".equals(message.senderType())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "用户消息不可作为客服回复发送");
        }
        String contentHash = contentHash(message.content());
        ObjectNode effective = supportMapper().createObjectNode();
        effective.put("ticket_id", ticket.id());
        effective.put("message_id", message.id());
        effective.put("content_hash", contentHash);
        effective.put("expected_ticket_version", ticket.version());
        String summary = ctx.summary() != null && !ctx.summary().isBlank() ? ctx.summary()
                : "发送客服回复 " + ticket.id();
        return new PreHookResult(effective, ticket.id(), ticket.version(), summary, ctx.evidence());
    }

    @Override
    public void validateDecision(ActionDecisionContext ctx) {
        EffectiveParams params = parseEffective(ctx.params());
        TicketRow ticket = ticketRepository.findById(params.ticketId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "工单不存在"));
        if (!ctx.storeId().equals(ticket.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "工单不属于当前店铺");
        }
        if ("CLOSED".equals(ticket.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "工单已关闭");
        }
        if (ticket.version() != params.expectedTicketVersion()
                || (ctx.expectedBizVersion() != null && ticket.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "工单版本已变化");
        }
        MessageRow message = messageRepository.findById(params.messageId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "消息不存在"));
        if (!ticket.id().equals(message.ticketId()) || !"DRAFT".equals(message.status())
                || !ctx.storeId().equals(message.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "消息状态不可发送");
        }
        if (!contentHash(message.content()).equals(params.contentHash())) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false,
                    "消息内容与草稿哈希不一致");
        }
    }

    @Override
    public ActionExecutionResult execute(ActionExecutionContext ctx) {
        EffectiveParams params = parseEffective(ctx.params());
        LocalDateTime now = ctx.now();
        TicketRow ticket = ticketRepository.findByIdForUpdate(params.ticketId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "工单不存在"));
        if (!ctx.storeId().equals(ticket.storeId())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "工单不属于当前店铺");
        }
        if ("CLOSED".equals(ticket.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "工单已关闭");
        }
        if (ticket.version() != params.expectedTicketVersion()
                || (ctx.expectedBizVersion() != null && ticket.version() != ctx.expectedBizVersion())) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "工单版本已变化");
        }
        MessageRow message = messageRepository.findByIdForUpdate(params.messageId()).orElseThrow(() ->
                new ActionExecutionException("STATE_CONFLICT", false, "消息不存在"));
        if (!ticket.id().equals(message.ticketId()) || !ctx.storeId().equals(message.storeId())
                || !"DRAFT".equals(message.status())) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "消息状态不可发送");
        }
        if (!contentHash(message.content()).equals(params.contentHash())) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false,
                    "消息内容与草稿哈希不一致");
        }
        int sent = messageRepository.markSent(message.id(), now);
        if (sent != 1) {
            throw new ActionExecutionException("STATE_CONFLICT", false, "消息状态并发冲突");
        }
        int updated = ticketRepository.updateStatus(ticket.id(), ticket.version(), "WAITING_USER",
                null, now);
        if (updated != 1) {
            throw new ActionExecutionException("VERSION_CONFLICT", false, "工单版本并发冲突");
        }
        Map<String, Object> beforeTicket = new LinkedHashMap<>();
        beforeTicket.put("status", ticket.status());
        Map<String, Object> afterTicket = new LinkedHashMap<>();
        afterTicket.put("ticket_id", ticket.id());
        afterTicket.put("status", "WAITING_USER");
        afterTicket.put("message_id", message.id());
        afterTicket.put("sender_type", message.senderType());
        afterTicket.put("approval_id", ctx.approvalId());
        afterTicket.put("version", ticket.version() + 1);
        securityAuditService.recordStore(ctx.storeId(), "USER", ctx.actorUserId(),
                OpsSupport.SOURCE_APPROVAL_WORKER, "SUPPORT_TICKET", ticket.id(),
                "SUPPORT_MESSAGE_SENT", beforeTicket, afterTicket);
        Map<String, Object> messagePayload = new LinkedHashMap<>();
        messagePayload.put("ticket_id", ticket.id());
        messagePayload.put("message_id", message.id());
        messagePayload.put("sender_type", message.senderType());
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "support.message.sent", ctx.storeId(), "SUPPORT_MESSAGE", message.id(), 1L,
                messagePayload, null));
        Map<String, Object> ticketPayload = new LinkedHashMap<>();
        ticketPayload.put("ticket_id", ticket.id());
        ticketPayload.put("status", "WAITING_USER");
        outboxEventService.append(new OutboxEventCommand(UuidV7.nextString(),
                "support.ticket.updated", ctx.storeId(), "SUPPORT_TICKET", ticket.id(),
                ticket.version() + 1, ticketPayload, null));
        ObjectNode result = supportMapper().createObjectNode();
        result.put("ticket_id", ticket.id());
        result.put("message_id", message.id());
        result.put("status", "SENT");
        result.put("ticket_status", "WAITING_USER");
        return new ActionExecutionResult(result);
    }

    private com.fasterxml.jackson.databind.ObjectMapper supportMapper() {
        return objectMapper;
    }

    private static RawIds parseRaw(JsonNode params) {
        String ticketId = text(params, "ticket_id");
        String messageId = text(params, "message_id");
        if (ticketId == null || !OpsSupport.isUuid(ticketId)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "ticket_id 必须为 UUID",
                    Map.of("field", "ticket_id"));
        }
        if (messageId == null || !OpsSupport.isUuid(messageId)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "message_id 必须为 UUID",
                    Map.of("field", "message_id"));
        }
        return new RawIds(ticketId, messageId);
    }

    private static EffectiveParams parseEffective(JsonNode params) {
        RawIds raw = parseRaw(params);
        String hash = text(params, "content_hash");
        JsonNode version = params == null ? null : params.get("expected_ticket_version");
        if (hash == null || !hash.matches("^[a-f0-9]{64}$")
                || version == null || !version.isIntegralNumber() || version.asLong() < 0) {
            throw new ActionExecutionException("APPROVAL_PARAMS_CHANGED", false, "客服回复确认参数非法");
        }
        return new EffectiveParams(raw.ticketId(), raw.messageId(), hash, version.asLong());
    }

    private static String text(JsonNode params, String field) {
        if (params == null || !params.has(field) || !params.get(field).isTextual()) {
            return null;
        }
        return params.get(field).asText();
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

    private record RawIds(String ticketId, String messageId) {
    }

    private record EffectiveParams(String ticketId, String messageId, String contentHash,
                                   long expectedTicketVersion) {
    }
}
