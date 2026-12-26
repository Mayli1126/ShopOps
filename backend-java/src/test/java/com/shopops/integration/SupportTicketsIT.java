package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.common.id.UuidV7;
import com.shopops.support.Batch2TestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestPropertySource(properties = "shopops.test.mock-action-handlers=false")
class SupportTicketsIT extends Batch2TestBase {

    @Test
    void mallCreateListDetailMessageIdempotencyPrivacy() {
        TestUser admin = newDirectUser("st_admin", "管理员");
        String store = newStore(admin, "Support Mall Store");
        TestUser buyer = newDirectUser("st_buyer", "买家");
        TestUser otherBuyer = newDirectUser("st_buyer2", "买家二");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String orderId = insertOrderRaw(store, buyer.id(), "PENDING_PAYMENT", now, null, null,
                null, null, null, 1000, 0, 0, 1000, 0);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("order_id", orderId);
        body.put("intent", "LOGISTICS");
        body.put("content", "  我的订单物流到哪里了？  ");
        ResponseEntity<JsonNode> created = postAuth("/api/mall/support/tickets", buyer, body, null);
        assertEquals(201, created.getStatusCode().value(), String.valueOf(created.getBody()));
        JsonNode ticket = created.getBody().path("data");
        String ticketId = ticket.path("id").asText();
        assertEquals(store, ticket.path("store_id").asText());
        assertEquals(buyer.id(), ticket.path("user_id").asText());
        assertEquals(orderId, ticket.path("order_id").asText());
        assertEquals("LOGISTICS", ticket.path("intent").asText());
        assertEquals("OPEN", ticket.path("status").asText());
        assertEquals("我的订单物流到哪里了？", ticket.path("messages").get(0).path("content").asText());
        assertEquals("USER", ticket.path("messages").get(0).path("sender_type").asText());
        assertEquals("SENT", ticket.path("messages").get(0).path("status").asText());
        assertEquals(buyer.id(), ticket.path("messages").get(0).path("sender_id").asText());
        assertFalse(ticket.path("messages").get(0).path("sent_at").isNull());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'SUPPORT_TICKET_CREATED' AND biz_id = ?", store, ticketId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'support.ticket.updated' AND aggregate_id = ?", store, ticketId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'support.message.sent' AND aggregate_id = ?", store,
                ticket.path("messages").get(0).path("id").asText()));

        assertEquals(400, postAuth("/api/mall/support/tickets", buyer,
                Map.of("content", "   "), null).getStatusCode().value());
        assertEquals(400, postAuth("/api/mall/support/tickets", buyer,
                Map.of("content", "x".repeat(5001)), null).getStatusCode().value());
        assertEquals(400, postAuth("/api/mall/support/tickets", buyer,
                Map.of("content", "意图错误", "intent", "BAD"), null).getStatusCode().value());
        assertEquals(404, postAuth("/api/mall/support/tickets", otherBuyer,
                Map.of("content", "越权", "order_id", orderId), null).getStatusCode().value());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'CROSS_STORE_ACCESS_DENIED'", store));

        ResponseEntity<JsonNode> noOrder = postAuth("/api/mall/support/tickets", buyer,
                Map.of("content", "无订单咨询"), null);
        assertEquals(201, noOrder.getStatusCode().value(), String.valueOf(noOrder.getBody()));
        String ticket2 = noOrder.getBody().path("data").path("id").asText();
        JsonNode tickets = getAuth("/api/mall/support/tickets?page=1&page_size=10&sort=-created_at",
                buyer).getBody().path("data");
        assertEquals(2, tickets.path("total").asInt());
        assertEquals(0, getAuth("/api/mall/support/tickets", otherBuyer).getBody()
                .path("data").path("total").asInt());
        JsonNode detail = getAuth("/api/mall/support/tickets/" + ticketId, buyer)
                .getBody().path("data");
        assertEquals(1, detail.path("messages").size());
        ResponseEntity<JsonNode> otherDetail = getAuth("/api/mall/support/tickets/" + ticketId,
                otherBuyer);
        assertEquals(404, otherDetail.getStatusCode().value(), String.valueOf(otherDetail.getBody()));

        String messageKey = key("mallmsg");
        ResponseEntity<JsonNode> appended = postAuth(
                "/api/mall/support/tickets/" + ticketId + "/messages", buyer,
                Map.of("content", "补充说明"), messageKey);
        assertEquals(201, appended.getStatusCode().value(), String.valueOf(appended.getBody()));
        assertEquals("USER", appended.getBody().path("data").path("sender_type").asText());
        String messageId = appended.getBody().path("data").path("id").asText();
        assertEquals(2, countRows("SELECT COUNT(*) FROM support_messages WHERE ticket_id = ?",
                ticketId));
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT version FROM support_tickets WHERE id = ?", Long.class, ticketId));
        ResponseEntity<JsonNode> appendReplay = postAuth(
                "/api/mall/support/tickets/" + ticketId + "/messages", buyer,
                Map.of("content", "补充说明"), messageKey);
        assertEquals(201, appendReplay.getStatusCode().value());
        assertEquals(messageId, appendReplay.getBody().path("data").path("id").asText());
        assertEquals(2, countRows("SELECT COUNT(*) FROM support_messages WHERE ticket_id = ?",
                ticketId));
        ResponseEntity<JsonNode> sameKeyDiffBody = postAuth(
                "/api/mall/support/tickets/" + ticketId + "/messages", buyer,
                Map.of("content", "不同内容"), messageKey);
        assertEquals(409, sameKeyDiffBody.getStatusCode().value(),
                String.valueOf(sameKeyDiffBody.getBody()));
        assertEquals("IDEMPOTENCY_CONFLICT", sameKeyDiffBody.getBody().path("code").asText());
        assertEquals(400, postAuth("/api/mall/support/tickets/" + ticket2 + "/messages", buyer,
                Map.of("content", "缺幂等键"), null).getStatusCode().value());
        assertNotNull(ticket2);
    }

    @Test
    void opsWorkflowTransitionsRolesSendReplyActionAndNotifications() {
        TestUser admin = newDirectUser("opst_admin", "管理员");
        String store = newStore(admin, "Support Ops Store");
        TestUser ops = newMember(store, "opst_ops", "OPS", "运营");
        TestUser cs = newMember(store, "opst_cs", "CS", "客服");
        TestUser approver = newMember(store, "opst_appr", "APPROVER", "审批人");
        TestUser buyer = newDirectUser("opst_buyer", "买家");
        TestUser otherBuyer = newDirectUser("opst_buyer2", "买家二");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        String orderId = insertOrderRaw(store, buyer.id(), "PENDING_PAYMENT", now, null, null,
                null, null, null, 1000, 0, 0, 1000, 0);
        String ticketId = createMallTicket(buyer, store, orderId, "COMPLAINT", "投诉内容");

        JsonNode list = opsGet(store, cs, "/api/ops/support/tickets?status=OPEN&intent=COMPLAINT")
                .getBody().path("data");
        assertEquals(1, list.path("total").asInt());
        assertEquals(ticketId, list.path("items").get(0).path("id").asText());
        assertEquals(400, opsGet(store, cs, "/api/ops/support/tickets?status=BAD")
                .getStatusCode().value());
        TestUser otherAdmin = newDirectUser("opst_other", "其他管理员");
        String otherStore = newStore(otherAdmin, "Other Support Store");
        assertEquals(0, opsGet(otherStore, otherAdmin, "/api/ops/support/tickets").getBody()
                .path("data").path("total").asInt());
        assertEquals(403, opsGet(otherStore, otherAdmin,
                "/api/ops/support/tickets/" + ticketId).getStatusCode().value());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'CROSS_STORE_ACCESS_DENIED'", store));

        assertEquals(400, opsPost(store, cs, "/api/ops/support/tickets/" + ticketId + "/assign",
                Map.of("assignee_id", otherBuyer.id())).getStatusCode().value());
        ResponseEntity<JsonNode> assigned = opsPost(store, cs,
                "/api/ops/support/tickets/" + ticketId + "/assign",
                Map.of("assignee_id", ops.id()));
        assertEquals(200, assigned.getStatusCode().value(), String.valueOf(assigned.getBody()));
        assertEquals(ops.id(), assigned.getBody().path("data").path("assignee_id").asText());
        assertEquals(1L, assigned.getBody().path("data").path("version").asLong());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'SUPPORT_TICKET_ASSIGNED' AND biz_id = ?", store, ticketId));

        String staffKey = key("staffmsg");
        Map<String, Object> staffBody = new LinkedHashMap<>();
        staffBody.put("content", "客服正在为您处理");
        staffBody.put("citations", List.of(Map.of("chunk_id", "c-1", "version", "v1")));
        ResponseEntity<JsonNode> staffMessage = opsPostKey(store, ops,
                "/api/ops/support/tickets/" + ticketId + "/messages", staffBody, staffKey);
        assertEquals(201, staffMessage.getStatusCode().value(), String.valueOf(staffMessage.getBody()));
        assertEquals("STAFF", staffMessage.getBody().path("data").path("sender_type").asText());
        assertEquals("SENT", staffMessage.getBody().path("data").path("status").asText());
        assertEquals("c-1", staffMessage.getBody().path("data").path("citations_json").get(0)
                .path("chunk_id").asText());
        String staffMessageId = staffMessage.getBody().path("data").path("id").asText();
        assertEquals("WAITING_USER", ticketStatus(ticketId));
        assertEquals(2L, ticketVersion(ticketId));
        ResponseEntity<JsonNode> staffReplay = opsPostKey(store, ops,
                "/api/ops/support/tickets/" + ticketId + "/messages", staffBody, staffKey);
        assertEquals(201, staffReplay.getStatusCode().value());
        assertEquals(staffMessageId, staffReplay.getBody().path("data").path("id").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                + "AND event_type = 'support.message.sent' AND aggregate_id = ?", store,
                staffMessageId));
        assertEquals(403, opsPostKey(store, approver,
                "/api/ops/support/tickets/" + ticketId + "/messages",
                Map.of("content", "越权"), key("staffbad")).getStatusCode().value());

        ResponseEntity<JsonNode> buyerMessage = postAuth(
                "/api/mall/support/tickets/" + ticketId + "/messages", buyer,
                Map.of("content", "补充投诉信息"), key("mallfollow"));
        assertEquals(201, buyerMessage.getStatusCode().value(), String.valueOf(buyerMessage.getBody()));
        assertEquals("OPEN", ticketStatus(ticketId));
        assertEquals(3L, ticketVersion(ticketId));

        assertEquals(400, opsPost(store, cs, "/api/ops/support/tickets/" + ticketId + "/transfer",
                Map.of("reason", "  ")).getStatusCode().value());
        ResponseEntity<JsonNode> transferred = opsPost(store, cs,
                "/api/ops/support/tickets/" + ticketId + "/transfer",
                Map.of("reason", "需要人工处理"));
        assertEquals(200, transferred.getStatusCode().value(), String.valueOf(transferred.getBody()));
        assertEquals("MANUAL", transferred.getBody().path("data").path("status").asText());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'SUPPORT_TICKET_TRANSFERRED' AND biz_id = ?", store, ticketId));

        ResponseEntity<JsonNode> resolved = opsPost(store, approver,
                "/api/ops/support/tickets/" + ticketId + "/resolve", Map.of("reason", "已处理"));
        assertEquals(200, resolved.getStatusCode().value(), String.valueOf(resolved.getBody()));
        assertEquals("RESOLVED", resolved.getBody().path("data").path("status").asText());
        long resolvedVersion = ticketVersion(ticketId);
        ResponseEntity<JsonNode> resolvedAgain = opsPost(store, approver,
                "/api/ops/support/tickets/" + ticketId + "/resolve", Map.of());
        assertEquals(200, resolvedAgain.getStatusCode().value());
        assertEquals(resolvedVersion, ticketVersion(ticketId));

        assertEquals(400, opsPost(store, ops, "/api/ops/support/tickets/" + ticketId + "/close",
                Map.of("reason", "")).getStatusCode().value());
        ResponseEntity<JsonNode> closed = opsPost(store, ops,
                "/api/ops/support/tickets/" + ticketId + "/close", Map.of("reason", "关闭工单"));
        assertEquals(200, closed.getStatusCode().value(), String.valueOf(closed.getBody()));
        assertEquals("CLOSED", closed.getBody().path("data").path("status").asText());
        assertFalse(closed.getBody().path("data").path("closed_at").isNull());
        long closedVersion = ticketVersion(ticketId);
        ResponseEntity<JsonNode> closedAgain = opsPost(store, ops,
                "/api/ops/support/tickets/" + ticketId + "/close", Map.of("reason", "重复关闭"));
        assertEquals(200, closedAgain.getStatusCode().value());
        assertEquals(closedVersion, ticketVersion(ticketId));
        assertEquals(409, opsPostKey(store, ops,
                "/api/ops/support/tickets/" + ticketId + "/messages",
                Map.of("content", "关闭后消息"), key("closedmsg")).getStatusCode().value());
        assertEquals(409, postAuth("/api/mall/support/tickets/" + ticketId + "/messages", buyer,
                Map.of("content", "关闭后用户消息"), key("closedusermsg")).getStatusCode().value());
        assertEquals(409, opsPost(store, ops, "/api/ops/support/tickets/" + ticketId + "/transfer",
                Map.of("reason", "关闭后转人工")).getStatusCode().value());

        // SEND_CUSTOMER_REPLY confirmation: DRAFT stays until confirmed.
        String ticket2 = createMallTicket(buyer, store, orderId, "HUMAN", "需要人工回复");
        String draftId = insertDraftMessage(store, ticket2, "AGENT", "草稿回复内容");
        ResponseEntity<JsonNode> replyProposal = propose(store, ops, key("reply"),
                "SEND_CUSTOMER_REPLY", "CONFIRMATION",
                Map.of("ticket_id", ticket2, "message_id", draftId), "发送回复", null);
        assertEquals(202, replyProposal.getStatusCode().value(),
                String.valueOf(replyProposal.getBody()));
        String replyApproval = replyProposal.getBody().path("data").path("approval_id").asText();
        assertEquals("DRAFT", messageStatus(draftId));
        assertEquals("OPEN", ticketStatus(ticket2));
        assertEquals(0L, ticketVersion(ticket2));
        ResponseEntity<JsonNode> confirmed = confirm(store, approver, replyApproval,
                key("replyconf"), "确认发送");
        assertEquals(200, confirmed.getStatusCode().value(), String.valueOf(confirmed.getBody()));
        assertEquals("EXECUTED", confirmed.getBody().path("data").path("status").asText());
        assertEquals("SENT", messageStatus(draftId));
        assertEquals("WAITING_USER", ticketStatus(ticket2));
        assertEquals(1L, ticketVersion(ticket2));
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT sent_at FROM support_messages WHERE id = ?", java.sql.Timestamp.class, draftId));
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'SUPPORT_MESSAGE_SENT' AND biz_id = ?", store, ticket2));

        String draft2 = insertDraftMessage(store, ticket2, "STAFF", "不会被发送的草稿");
        String rejectApproval = propose(store, ops, key("replyrej"), "SEND_CUSTOMER_REPLY",
                "CONFIRMATION", Map.of("ticket_id", ticket2, "message_id", draft2), "发送回复", null)
                .getBody().path("data").path("approval_id").asText();
        ResponseEntity<JsonNode> rejected = reject(store, approver, rejectApproval,
                key("replyrejdec"), "拒绝发送");
        assertEquals(200, rejected.getStatusCode().value(), String.valueOf(rejected.getBody()));
        assertEquals("DRAFT", messageStatus(draft2));
        assertEquals("WAITING_USER", ticketStatus(ticket2));
        assertEquals(1L, ticketVersion(ticket2));

        String draft3 = insertDraftMessage(store, ticket2, "STAFF", "版本变化草稿");
        String tamperedApproval = propose(store, ops, key("replytamper"),
                "SEND_CUSTOMER_REPLY", "CONFIRMATION",
                Map.of("ticket_id", ticket2, "message_id", draft3), "发送回复", null)
                .getBody().path("data").path("approval_id").asText();
        jdbcTemplate.update("UPDATE support_tickets SET version = version + 1 WHERE id = ?", ticket2);
        ResponseEntity<JsonNode> tampered = confirm(store, approver, tamperedApproval,
                key("replytamperdec"), "确认发送");
        assertEquals(409, tampered.getStatusCode().value(), String.valueOf(tampered.getBody()));
        assertEquals("VERSION_CONFLICT", tampered.getBody().path("code").asText());
        assertEquals("DRAFT", messageStatus(draft3));
        assertEquals("WAITING_USER", ticketStatus(ticket2));

        // Notification list/read privacy and audience separation.
        insertNotificationRaw(store, buyer.id(), "USER", "ORDER_SHIPPED", "发货通知",
                "您的订单已发货", "CREATED");
        insertNotificationRaw(store, otherBuyer.id(), "USER", "ORDER_SHIPPED", "他人通知",
                "他人内容", "CREATED");
        insertNotificationRaw(store, null, "STORE_OPS", "EXPEDITE_WAREHOUSE", "催仓通知",
                "内部催仓", "CREATED");
        insertNotificationRaw(otherStore, otherAdmin.id(), "USER", "ORDER_SHIPPED", "跨店通知",
                "跨店内容", "CREATED");
        JsonNode mallNotifications = getAuth("/api/mall/notifications?status=CREATED", buyer)
                .getBody().path("data");
        assertEquals(1, mallNotifications.path("total").asInt());
        String userNotificationId = mallNotifications.path("items").get(0).path("id").asText();
        assertEquals(buyer.id(), mallNotifications.path("items").get(0).path("user_id").asText());
        ResponseEntity<JsonNode> readUser = postAuth(
                "/api/mall/notifications/" + userNotificationId + "/read", buyer, Map.of(), null);
        assertEquals(200, readUser.getStatusCode().value(), String.valueOf(readUser.getBody()));
        assertEquals("READ", readUser.getBody().path("data").path("status").asText());
        assertFalse(readUser.getBody().path("data").path("read_at").isNull());
        assertEquals(200, postAuth("/api/mall/notifications/" + userNotificationId + "/read",
                buyer, Map.of(), null).getStatusCode().value());
        assertEquals(404, postAuth("/api/mall/notifications/" + userNotificationId + "/read",
                otherBuyer, Map.of(), null).getStatusCode().value());
        assertEquals(1, countRows("SELECT COUNT(*) FROM audit_logs WHERE store_id = ? "
                + "AND action = 'NOTIFICATION_READ' AND actor_id = ?", store, buyer.id()));

        JsonNode opsNotifications = opsGet(store, cs, "/api/ops/notifications?status=CREATED")
                .getBody().path("data");
        assertEquals(1, opsNotifications.path("total").asInt());
        String opsNotificationId = opsNotifications.path("items").get(0).path("id").asText();
        assertEquals("STORE_OPS", opsNotifications.path("items").get(0).path("audience").asText());
        assertEquals(200, opsPost(store, cs, "/api/ops/notifications/" + opsNotificationId + "/read",
                Map.of()).getStatusCode().value());
        assertEquals(403, opsPost(otherStore, otherAdmin,
                "/api/ops/notifications/" + opsNotificationId + "/read",
                Map.of()).getStatusCode().value());
        assertEquals(404, opsPost(store, cs, "/api/ops/notifications/" + userNotificationId + "/read",
                Map.of()).getStatusCode().value());
    }

    private String insertDraftMessage(String storeId, String ticketId, String senderType,
                                      String content) {
        String id = UuidV7.nextString();
        jdbcTemplate.update(
                "INSERT INTO support_messages (id, ticket_id, store_id, sender_type, sender_id, "
                        + "content, citations_json, status, run_id, sent_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, NULL, ?, NULL, 'DRAFT', NULL, NULL, NOW(3), NOW(3))",
                id, ticketId, storeId, senderType, content);
        return id;
    }

    private String ticketStatus(String ticketId) {
        return jdbcTemplate.queryForObject("SELECT status FROM support_tickets WHERE id = ?",
                String.class, ticketId);
    }

    private long ticketVersion(String ticketId) {
        Long value = jdbcTemplate.queryForObject("SELECT version FROM support_tickets WHERE id = ?",
                Long.class, ticketId);
        return value == null ? 0L : value;
    }

    private String messageStatus(String messageId) {
        return jdbcTemplate.queryForObject("SELECT status FROM support_messages WHERE id = ?",
                String.class, messageId);
    }

    private static String key(String prefix) {
        return prefix + "-" + UuidV7.nextString();
    }
}
