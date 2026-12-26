package com.shopops.support.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopops.common.audit.SecurityAuditService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.HttpIdempotencyCoordinator;
import com.shopops.common.json.JsonCanonicalizer;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.security.StoreContext;
import com.shopops.common.security.StoreContextHolder;
import com.shopops.common.support.OpsSupport;
import com.shopops.common.web.PageQuery;
import com.shopops.common.web.PageResult;
import com.shopops.order.repository.OrderRepository;
import com.shopops.order.repository.OrderRows.OrderRow;
import com.shopops.support.dto.MallSupportMessageRequest;
import com.shopops.support.dto.SupportMessageResponse;
import com.shopops.support.dto.SupportTicketCreateRequest;
import com.shopops.support.dto.SupportTicketResponse;
import com.shopops.support.repository.SupportMessageRepository;
import com.shopops.support.repository.SupportRows.MessageRow;
import com.shopops.support.repository.SupportRows.TicketRow;
import com.shopops.support.repository.SupportTicketRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** D26 consumer support ticket creation, listing, detail and append message APIs. */
@Service
public class SupportTicketService {
    private final SupportTicketRepository ticketRepository;
    private final SupportMessageRepository messageRepository;
    private final OrderRepository orderRepository;
    private final SupportViewMapper viewMapper;
    private final HttpIdempotencyCoordinator idempotencyCoordinator;
    private final SecurityAuditService securityAuditService;
    private final OutboxEventService outboxEventService;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public SupportTicketService(SupportTicketRepository ticketRepository,
                                SupportMessageRepository messageRepository,
                                OrderRepository orderRepository,
                                SupportViewMapper viewMapper,
                                HttpIdempotencyCoordinator idempotencyCoordinator,
                                SecurityAuditService securityAuditService,
                                OutboxEventService outboxEventService,
                                ObjectMapper objectMapper,
                                JdbcTemplate jdbcTemplate,
                                PlatformTransactionManager transactionManager) {
        this.ticketRepository = ticketRepository;
        this.messageRepository = messageRepository;
        this.orderRepository = orderRepository;
        this.viewMapper = viewMapper;
        this.idempotencyCoordinator = idempotencyCoordinator;
        this.securityAuditService = securityAuditService;
        this.outboxEventService = outboxEventService;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public SupportTicketResponse create(String userId, String storeHeader,
                                        SupportTicketCreateRequest request) {
        requireUser(userId);
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        String content = requireContent(request.content());
        String intent = request.intent() == null || request.intent().isBlank() ? null
                : OpsSupport.validateEnum(request.intent(), "intent", SupportConstants.INTENTS, false);
        String orderIdInput = request.orderId() == null || request.orderId().isBlank() ? null
                : OpsSupport.requireUuid(request.orderId(), "order_id");
        String resolvedStoreId;
        if (orderIdInput != null) {
            OrderRow order = orderRepository.findById(orderIdInput).orElse(null);
            if (order == null) {
                throw new ApiException(ErrorCode.NOT_FOUND, "订单不存在");
            }
            if (!userId.equals(order.userId())) {
                securityAuditService.recordAccessDenied(order.storeId(), userId,
                        OpsSupport.SOURCE_MALL_API, "CROSS_STORE_ACCESS_DENIED",
                        "order_belongs_to_other_user", "/api/mall/support/tickets");
                throw new ApiException(ErrorCode.NOT_FOUND, "订单不存在");
            }
            resolvedStoreId = order.storeId();
        } else {
            resolvedStoreId = resolveStoreId(userId, storeHeader);
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String ticketId = UuidV7.nextString();
        String messageId = UuidV7.nextString();
        String finalIntent = intent;
        String storeId = resolvedStoreId;
        transactionTemplate.executeWithoutResult(tx -> {
            ticketRepository.insert(ticketId, storeId, userId, orderIdInput, finalIntent, null,
                    "OPEN", null, "MALL", null, null, now);
            messageRepository.insert(messageId, ticketId, storeId, "USER", userId, content, null,
                    "SENT", null, now, now);
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("ticket_id", ticketId);
            after.put("store_id", storeId);
            after.put("user_id", userId);
            after.put("order_id", orderIdInput);
            after.put("intent", finalIntent);
            after.put("status", "OPEN");
            after.put("channel", "MALL");
            after.put("message_id", messageId);
            after.put("content_length", content.length());
            securityAuditService.recordStore(storeId, "USER", userId,
                    OpsSupport.SOURCE_MALL_API, "SUPPORT_TICKET", ticketId,
                    "SUPPORT_TICKET_CREATED", null, after);
            emitTicketUpdated(storeId, ticketId, "OPEN", 1L);
            emitMessageSent(storeId, ticketId, messageId, "USER");
        });
        return ticketResponse(ticketRepository.findById(ticketId).orElseThrow());
    }

    public PageResult<SupportTicketResponse> listMine(String userId, Integer page,
                                                      Integer pageSize, String sort) {
        requireUser(userId);
        PageQuery query = OpsSupport.validatePage(page, pageSize);
        String sortValue = OpsSupport.validateSort(sort);
        long total = ticketRepository.count(null, userId, null, null, null);
        List<SupportTicketResponse> items = ticketRepository
                .list(null, userId, null, null, null, sortValue, query.pageSize(), query.offset())
                .stream().map(this::ticketResponse).toList();
        return PageResult.of(items, total, query);
    }

    public SupportTicketResponse getMine(String userId, String ticketId) {
        requireUser(userId);
        OpsSupport.requireUuidPath(ticketId, "工单不存在");
        TicketRow ticket = ticketRepository.findById(ticketId).orElse(null);
        if (ticket == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "工单不存在");
        }
        if (!userId.equals(ticket.userId())) {
            securityAuditService.recordAccessDenied(ticket.storeId(), userId,
                    OpsSupport.SOURCE_MALL_API, "CROSS_STORE_ACCESS_DENIED",
                    "ticket_belongs_to_other_user", "/api/mall/support/tickets/" + ticketId);
            throw new ApiException(ErrorCode.NOT_FOUND, "工单不存在");
        }
        return ticketResponse(ticket);
    }

    public SupportMessageResponse appendMessage(String userId, String ticketId, String idempotencyKey,
                                                MallSupportMessageRequest request) {
        requireUser(userId);
        OpsSupport.requireUuidPath(ticketId, "工单不存在");
        if (request == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "请求体不能为空");
        }
        String content = requireContent(request.content());
        TicketRow snapshot = ticketRepository.findById(ticketId).orElse(null);
        if (snapshot == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "工单不存在");
        }
        if (!userId.equals(snapshot.userId())) {
            securityAuditService.recordAccessDenied(snapshot.storeId(), userId,
                    OpsSupport.SOURCE_MALL_API, "CROSS_STORE_ACCESS_DENIED",
                    "ticket_belongs_to_other_user", "/api/mall/support/tickets/" + ticketId + "/messages");
            throw new ApiException(ErrorCode.NOT_FOUND, "工单不存在");
        }
        String scope = "POST:/api/mall/support/tickets/" + ticketId + "/messages:" + userId;
        String hash = contentHash(content);
        HttpIdempotencyCoordinator.Claim claim = idempotencyCoordinator.claim(null, scope,
                idempotencyKey, hash, "SUPPORT_MESSAGE");
        if (claim.replay()) {
            return parseMessageReplay(claim.responseBodyJson());
        }
        try {
            SupportMessageResponse response = transactionTemplate.execute(tx ->
                    appendMessageInTx(userId, ticketId, content, scope, idempotencyKey));
            if (response == null) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR, "消息发送失败");
            }
            return response;
        } catch (RuntimeException ex) {
            idempotencyCoordinator.fail(scope, idempotencyKey);
            throw ex;
        }
    }

    private SupportMessageResponse appendMessageInTx(String userId, String ticketId, String content,
                                                     String scope, String idempotencyKey) {
        TicketRow ticket = ticketRepository.findByIdForUpdate(ticketId).orElseThrow(() ->
                new ApiException(ErrorCode.NOT_FOUND, "工单不存在"));
        if (!userId.equals(ticket.userId())) {
            throw new ApiException(ErrorCode.NOT_FOUND, "工单不存在");
        }
        if ("CLOSED".equals(ticket.status())) {
            throw new ApiException(ErrorCode.STATE_CONFLICT, "工单已关闭，不能追加消息",
                    Map.of("status", "CLOSED"));
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String messageId = UuidV7.nextString();
        messageRepository.insert(messageId, ticketId, ticket.storeId(), "USER", userId, content,
                null, "SENT", null, now, now);
        String targetStatus = "WAITING_USER".equals(ticket.status())
                || "RESOLVED".equals(ticket.status()) ? "OPEN" : ticket.status();
        int updated = ticketRepository.updateStatus(ticket.id(), ticket.version(), targetStatus,
                null, now);
        if (updated != 1) {
            throw new ApiException(ErrorCode.VERSION_CONFLICT, "工单版本并发冲突");
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("ticket_id", ticket.id());
        after.put("message_id", messageId);
        after.put("sender_type", "USER");
        after.put("status", targetStatus);
        after.put("content_length", content.length());
        securityAuditService.recordStore(ticket.storeId(), "USER", userId,
                OpsSupport.SOURCE_MALL_API, "SUPPORT_TICKET", ticket.id(),
                "SUPPORT_MESSAGE_SENT", null, after);
        emitMessageSent(ticket.storeId(), ticket.id(), messageId, "USER");
        emitTicketUpdated(ticket.storeId(), ticket.id(), targetStatus, ticket.version() + 1);
        MessageRow message = messageRepository.findById(messageId).orElseThrow();
        SupportMessageResponse response = viewMapper.toMessage(message);
        idempotencyCoordinator.completeInTransaction(scope, idempotencyKey, 201, response,
                "SUPPORT_MESSAGE", messageId);
        return response;
    }

    private String resolveStoreId(String userId, String storeHeader) {
        if (storeHeader != null && OpsSupport.isUuid(storeHeader.trim())) {
            String candidate = storeHeader.trim();
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM stores WHERE id = ? AND status = 'ACTIVE' "
                            + "AND deleted_at IS NULL", Integer.class, candidate);
            if (count != null && count > 0) {
                return candidate;
            }
        }
        List<String> orderStores = jdbcTemplate.queryForList(
                "SELECT store_id FROM orders WHERE user_id = ? ORDER BY created_at DESC, id ASC LIMIT 1",
                String.class, userId);
        if (!orderStores.isEmpty()) {
            return orderStores.get(0);
        }
        List<String> activeStores = jdbcTemplate.queryForList(
                "SELECT id FROM stores WHERE status = 'ACTIVE' AND deleted_at IS NULL "
                        + "ORDER BY created_at ASC, id ASC LIMIT 1", String.class);
        if (!activeStores.isEmpty()) {
            return activeStores.get(0);
        }
        throw new ApiException(ErrorCode.VALIDATION_ERROR, "无法确定工单所属店铺",
                Map.of("field", "order_id"));
    }

    SupportTicketResponse ticketResponse(TicketRow row) {
        return viewMapper.toTicket(row, messageRepository.listByTicket(row.id()));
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

    private String contentHash(String content) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("content", content);
        return JsonCanonicalizer.sha256Hex(node);
    }

    static String requireContent(String raw) {
        if (raw == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "content 不能为空",
                    Map.of("field", "content"));
        }
        String content = raw.trim();
        if (content.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "content 不能为空",
                    Map.of("field", "content"));
        }
        if (content.length() > 5000) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "content 长度不能超过 5000",
                    Map.of("field", "content"));
        }
        return content;
    }

    static void requireUser(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.description());
        }
    }
}
