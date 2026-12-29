package com.shopops.integration;

import com.shopops.common.id.UuidV7;
import com.shopops.common.outbox.OutboxEnvelope;
import com.shopops.common.outbox.OutboxEventCommand;
import com.shopops.common.outbox.OutboxEventService;
import com.shopops.common.outbox.OutboxPublisher;
import com.shopops.common.outbox.OutboxRelayRepository;
import com.shopops.common.outbox.OutboxRelayService;
import com.shopops.common.trace.TraceContextHolder;
import com.shopops.support.ApprovalTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

class OutboxRelayIT extends ApprovalTestBase {

    @Autowired
    private OutboxRelayService relayService;

    @Autowired
    private OutboxRelayRepository relayRepository;

    @Autowired
    private OutboxEventService outboxEventService;

    @MockBean
    private OutboxPublisher publisher;

    @AfterEach
    void resetPublisherAndOutbox() {
        reset(publisher);
        for (String storeId : createdStoreIds) {
            jdbcTemplate.update("DELETE FROM outbox_events WHERE store_id = ?", storeId);
        }
    }

    @Test
    void publishesPendingRowWithExactEnvelopeAndMarksPublished() {
        TestUser admin = newDirectUser("ob_admin", "管理员");
        String store = newStore(admin, "Outbox Store");
        String eventId = UuidV7.nextString();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("order_id", UuidV7.nextString());
        payload.put("status", "PAID");
        outboxEventService.append(new OutboxEventCommand(eventId, "order.paid", store, "ORDER",
                UuidV7.nextString(), 3L, payload, "trace-outbox-0001"));

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT id, created_at, status, retry_count, published_at FROM outbox_events "
                        + "WHERE event_id = ?", eventId);
        String rowId = String.valueOf(row.get("id"));
        assertEquals("PENDING", row.get("status"));
        assertEquals(0, ((Number) row.get("retry_count")).intValue());
        assertNull(row.get("published_at"));
        LocalDateTime createdAt = local(row.get("created_at"));

        List<String> publisherMdcTraces = new ArrayList<>();
        doAnswer(invocation -> {
            publisherMdcTraces.add(MDC.get("trace_id"));
            return null;
        }).when(publisher).publish(any(OutboxEnvelope.class));
        assertEquals(1, relayService.relayOnce());
        assertEquals(List.of("trace-outbox-0001"), publisherMdcTraces);
        assertNull(MDC.get("trace_id"));
        assertNull(MDC.get("request_id"));
        assertTrue(TraceContextHolder.current().isEmpty());

        ArgumentCaptor<OutboxEnvelope> captor = ArgumentCaptor.forClass(OutboxEnvelope.class);
        verify(publisher).publish(captor.capture());
        OutboxEnvelope envelope = captor.getValue();
        Map<String, Object> wire = envelope.toMap();
        assertEquals(List.of("event_id", "event_type", "occurred_at", "trace_id", "store_id",
                "aggregate_type", "aggregate_id", "aggregate_version", "payload"),
                List.copyOf(wire.keySet()));
        assertEquals(eventId, envelope.eventId());
        assertEquals("order.paid", envelope.eventType());
        assertEquals("trace-outbox-0001", envelope.traceId());
        assertEquals(store, envelope.storeId());
        assertEquals("ORDER", envelope.aggregateType());
        assertEquals(3L, envelope.aggregateVersion());
        assertEquals(payload, envelope.payload());
        assertEquals(java.time.format.DateTimeFormatter.ISO_INSTANT.format(
                createdAt.toInstant(ZoneOffset.UTC)), envelope.occurredAt());

        OutboxEnvelope storedEnvelope = OutboxEnvelope.from(
                relayRepository.lockById(rowId).orElseThrow(), new com.fasterxml.jackson.databind.ObjectMapper());
        assertEquals(envelope.eventId(), storedEnvelope.eventId());

        Map<String, Object> after = jdbcTemplate.queryForMap(
                "SELECT status, published_at, last_error, next_attempt_at FROM outbox_events WHERE id = ?",
                rowId);
        assertEquals("PUBLISHED", after.get("status"));
        assertNotNull(after.get("published_at"));
        assertNull(after.get("last_error"));
        assertNull(after.get("next_attempt_at"));

        // Published rows are never published again.
        assertEquals(0, relayService.relayOnce());
        verify(publisher).publish(any(OutboxEnvelope.class));
    }

    @Test
    void failureIncrementsRetryAndBacksOffThenRetriesAtLeastOnce() {
        TestUser admin = newDirectUser("obf_admin", "管理员");
        String store = newStore(admin, "Outbox Failure Store");
        String eventId = UuidV7.nextString();
        outboxEventService.append(new OutboxEventCommand(eventId, "support.ticket.updated", store,
                "SUPPORT_TICKET", UuidV7.nextString(), 1L, Map.of("ticket_id", UuidV7.nextString()),
                null));
        String rowId = jdbcTemplate.queryForObject(
                "SELECT id FROM outbox_events WHERE event_id = ?", String.class, eventId);

        doThrow(new RuntimeException("broker temporarily down")).when(publisher)
                .publish(any(OutboxEnvelope.class));
        assertEquals(0, relayService.relayOnce());
        Map<String, Object> failed = jdbcTemplate.queryForMap(
                "SELECT status, retry_count, next_attempt_at, last_error, published_at, created_at "
                        + "FROM outbox_events WHERE id = ?", rowId);
        assertEquals("PENDING", failed.get("status"));
        assertEquals(1, ((Number) failed.get("retry_count")).intValue());
        assertNotNull(failed.get("next_attempt_at"));
        assertTrue(local(failed.get("next_attempt_at")).isAfter(local(failed.get("created_at"))));
        assertEquals("broker temporarily down", failed.get("last_error"));
        assertNull(failed.get("published_at"));

        // Immediate next scan respects next_attempt_at backoff.
        reset(publisher);
        doNothing().when(publisher).publish(any(OutboxEnvelope.class));
        assertEquals(0, relayService.relayOnce());
        verify(publisher, never()).publish(any(OutboxEnvelope.class));

        // Simulate backoff elapsed.
        LocalDateTime past = LocalDateTime.now(ZoneOffset.UTC).minusSeconds(1);
        jdbcTemplate.update("UPDATE outbox_events SET next_attempt_at = ?, updated_at = ? WHERE id = ?",
                past, past, rowId);
        List<String> retryMdcTraces = new ArrayList<>();
        doAnswer(invocation -> {
            retryMdcTraces.add(MDC.get("trace_id"));
            return null;
        }).when(publisher).publish(any(OutboxEnvelope.class));
        assertEquals(1, relayService.relayOnce());
        ArgumentCaptor<OutboxEnvelope> captor = ArgumentCaptor.forClass(OutboxEnvelope.class);
        verify(publisher).publish(captor.capture());
        // trace_id null fallback is deterministic event_id so the envelope remains valid.
        assertEquals(eventId, captor.getValue().traceId());
        assertEquals(List.of(eventId), retryMdcTraces);
        assertNull(MDC.get("trace_id"));
        assertTrue(TraceContextHolder.current().isEmpty());
        assertEquals(eventId, jdbcTemplate.queryForObject(
                "SELECT trace_id FROM outbox_events WHERE id = ?", String.class, rowId));
        Map<String, Object> published = jdbcTemplate.queryForMap(
                "SELECT status, retry_count, published_at, last_error FROM outbox_events WHERE id = ?",
                rowId);
        assertEquals("PUBLISHED", published.get("status"));
        assertEquals(1, ((Number) published.get("retry_count")).intValue());
        assertNotNull(published.get("published_at"));
        assertNull(published.get("last_error"));
        assertFalse(local(published.get("published_at"))
                .isBefore(local(failed.get("next_attempt_at")).minusDays(1)));
    }

    private static LocalDateTime local(Object value) {
        if (value instanceof LocalDateTime ldt) {
            return ldt;
        }
        if (value instanceof Timestamp ts) {
            return ts.toLocalDateTime();
        }
        throw new IllegalArgumentException("Not a datetime: " + value);
    }
}
