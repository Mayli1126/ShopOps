package com.shopops.integration;

import com.shopops.audit.AuditLogCommand;
import com.shopops.audit.AuditLogService;
import com.shopops.common.event.ProcessedEventService;
import com.shopops.common.id.UuidV7;
import com.shopops.common.idempotency.IdempotencyBeginCommand;
import com.shopops.common.idempotency.IdempotencyRecordService;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.trace.TraceContext;
import com.shopops.common.trace.TraceContextHolder;
import com.shopops.support.AbstractIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditOutboxIdempotencyIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private OutboxEventService outboxEventService;

    @Autowired
    private ProcessedEventService processedEventService;

    @Autowired
    private IdempotencyRecordService idempotencyRecordService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM audit_logs");
        jdbcTemplate.update("DELETE FROM outbox_events");
        jdbcTemplate.update("DELETE FROM processed_events");
        jdbcTemplate.update("DELETE FROM idempotency_records");
        TraceContextHolder.clear();
    }

    @Test
    void auditAppendPersistsAppendOnlyRowAndUsesTraceContext() {
        TraceContextHolder.set(new TraceContext("trace-audit-1", "req-audit-1"));
        try {
            String id = auditLogService.append(new AuditLogCommand(
                    UuidV7.nextString(), "STAFF", UuidV7.nextString(), "OPS_API",
                    "PRODUCT", UuidV7.nextString(), "PRODUCT_CREATED",
                    Map.of("status", "DRAFT"), Map.of("status", "PENDING_REVIEW"),
                    null, null, null));
            assertNotNull(id);

            Map<String, Object> row = jdbcTemplate.queryForMap(
                    "SELECT store_id, actor_type, source, biz_type, action, before_json, after_json, trace_id "
                            + "FROM audit_logs WHERE id = ?", id);
            assertEquals("STAFF", row.get("actor_type"));
            assertEquals("OPS_API", row.get("source"));
            assertEquals("PRODUCT_CREATED", row.get("action"));
            assertEquals("trace-audit-1", row.get("trace_id"));
            assertTrue(String.valueOf(row.get("before_json")).contains("DRAFT"));
            assertTrue(String.valueOf(row.get("after_json")).contains("PENDING_REVIEW"));
        } finally {
            TraceContextHolder.clear();
        }
    }

    @Test
    void outboxAppendWritesPendingEventAndRejectsDuplicateEventId() {
        String eventId = UuidV7.nextString();
        OutboxEventCommand command = new OutboxEventCommand(
                eventId, "order.created", UuidV7.nextString(), "ORDER", UuidV7.nextString(), 1L,
                Map.of("order_id", "order-1"), null);
        assertEquals(eventId, outboxEventService.append(command));

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT event_id, event_type, status, retry_count, payload_json FROM outbox_events WHERE event_id = ?",
                eventId);
        assertEquals(eventId, row.get("event_id"));
        assertEquals("order.created", row.get("event_type"));
        assertEquals("PENDING", row.get("status"));
        assertEquals(0, ((Number) row.get("retry_count")).intValue());
        assertTrue(String.valueOf(row.get("payload_json")).contains("order-1"));

        assertThrows(DataIntegrityViolationException.class, () -> outboxEventService.append(command));
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE event_id = ?", Integer.class, eventId);
        assertEquals(1, count);
    }

    @Test
    void processedEventsAreIdempotentPerConsumer() {
        assertTrue(processedEventService.tryMarkProcessed("event-1", "inventory-consumer"));
        assertFalse(processedEventService.tryMarkProcessed("event-1", "inventory-consumer"));
        assertTrue(processedEventService.tryMarkProcessed("event-1", "order-consumer"));
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM processed_events WHERE event_id = 'event-1'", Integer.class);
        assertEquals(2, count);
    }

    @Test
    void idempotencyRecordsSupportBeginFindCompleteFailAndUniqueScopeKey() {
        String scope = "POST:/api/mall/orders:" + UuidV7.nextString();
        String key = "idem-" + UuidV7.nextString();
        IdempotencyBeginCommand command = new IdempotencyBeginCommand(
                UuidV7.nextString(), scope, key, "a".repeat(64), null, null,
                LocalDateTime.now(ZoneOffset.UTC).plusHours(1));
        var created = idempotencyRecordService.begin(command);
        assertNotNull(created.getId());
        var found = idempotencyRecordService.find(scope, key);
        assertTrue(found.isPresent());
        assertEquals("IN_PROGRESS", found.get().getStatus());

        assertThrows(DataIntegrityViolationException.class, () -> idempotencyRecordService.begin(command));

        idempotencyRecordService.complete(scope, key, 201, Map.of("order_id", "o-1"), "ORDER", "o-1");
        var completed = idempotencyRecordService.find(scope, key).orElseThrow();
        assertEquals("COMPLETED", completed.getStatus());
        assertEquals(201, completed.getResponseStatus());
        assertTrue(completed.getResponseBodyJson().contains("o-1"));
        assertEquals("ORDER", completed.getResourceType());

        String failKey = "idem-" + UuidV7.nextString();
        idempotencyRecordService.begin(new IdempotencyBeginCommand(
                UuidV7.nextString(), scope, failKey, "b".repeat(64), null, null, null));
        idempotencyRecordService.fail(scope, failKey);
        assertEquals("FAILED", idempotencyRecordService.find(scope, failKey).orElseThrow().getStatus());
    }
}
