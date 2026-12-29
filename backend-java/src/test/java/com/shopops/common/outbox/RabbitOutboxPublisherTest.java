package com.shopops.common.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class RabbitOutboxPublisherTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void declaresDurableTopologyAndPublishesPersistentJsonEnvelopeWithIds() throws Exception {
        RabbitTemplate template = mock(RabbitTemplate.class);
        AmqpAdmin admin = mock(AmqpAdmin.class);
        RabbitOutboxPublisher publisher = new RabbitOutboxPublisher(template, admin, objectMapper,
                "shopops.events", "shopops.agent.events", "#");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ticket_id", "00000000-0000-7000-8000-000000000001");
        payload.put("status", "OPEN");
        OutboxEnvelope envelope = new OutboxEnvelope(
                "00000000-0000-7000-8000-000000000002", "support.ticket.updated",
                "2026-12-27T10:11:12.123Z", "trace-rabbit-1",
                "00000000-0000-7000-8000-000000000003", "SUPPORT_TICKET",
                "00000000-0000-7000-8000-000000000001", 2L, payload);
        List<String> mdcTraces = new ArrayList<>();
        doAnswer(invocation -> {
            mdcTraces.add(MDC.get("trace_id"));
            return null;
        }).when(template).send(eq("shopops.events"), eq("support.ticket.updated"), any(Message.class));

        publisher.publish(envelope);
        // Topology declared once even across multiple publishes.
        publisher.publish(envelope);

        assertEquals(List.of("trace-rabbit-1", "trace-rabbit-1"), mdcTraces);
        assertNull(MDC.get("trace_id"));

        ArgumentCaptor<TopicExchange> exchangeCaptor = ArgumentCaptor.forClass(TopicExchange.class);
        verify(admin).declareExchange(exchangeCaptor.capture());
        TopicExchange exchange = exchangeCaptor.getValue();
        assertEquals("shopops.events", exchange.getName());
        assertEquals("topic", exchange.getType());
        assertTrue(exchange.isDurable());
        assertFalse(exchange.isAutoDelete());
        ArgumentCaptor<Queue> queueCaptor = ArgumentCaptor.forClass(Queue.class);
        verify(admin).declareQueue(queueCaptor.capture());
        Queue queue = queueCaptor.getValue();
        assertEquals("shopops.agent.events", queue.getName());
        assertTrue(queue.isDurable());
        ArgumentCaptor<Binding> bindingCaptor = ArgumentCaptor.forClass(Binding.class);
        verify(admin).declareBinding(bindingCaptor.capture());
        Binding binding = bindingCaptor.getValue();
        assertEquals("shopops.events", binding.getExchange());
        assertEquals("shopops.agent.events", binding.getDestination());
        assertEquals("#", binding.getRoutingKey());

        ArgumentCaptor<Message> messageCaptor = ArgumentCaptor.forClass(Message.class);
        verify(template, times(2)).send(eq("shopops.events"), eq("support.ticket.updated"),
                messageCaptor.capture());
        Message message = messageCaptor.getAllValues().get(0);
        MessageProperties props = message.getMessageProperties();
        assertEquals("00000000-0000-7000-8000-000000000002", props.getMessageId());
        assertEquals("trace-rabbit-1", props.getCorrelationId());
        assertEquals(MessageDeliveryMode.PERSISTENT, props.getDeliveryMode());
        assertEquals(MessageProperties.CONTENT_TYPE_JSON, props.getContentType());
        JsonNode body = objectMapper.readTree(message.getBody());
        assertEquals(9, body.size());
        assertEquals("00000000-0000-7000-8000-000000000002", body.path("event_id").asText());
        assertEquals("support.ticket.updated", body.path("event_type").asText());
        assertEquals("2026-12-27T10:11:12.123Z", body.path("occurred_at").asText());
        assertEquals("trace-rabbit-1", body.path("trace_id").asText());
        assertEquals("00000000-0000-7000-8000-000000000003", body.path("store_id").asText());
        assertEquals("SUPPORT_TICKET", body.path("aggregate_type").asText());
        assertEquals("00000000-0000-7000-8000-000000000001", body.path("aggregate_id").asText());
        assertEquals(2, body.path("aggregate_version").asInt());
        assertEquals("OPEN", body.path("payload").path("status").asText());
        assertEquals(List.of("event_id", "event_type", "occurred_at", "trace_id", "store_id",
                        "aggregate_type", "aggregate_id", "aggregate_version", "payload"),
                fieldNames(body));
    }

    private static List<String> fieldNames(JsonNode node) {
        java.util.ArrayList<String> names = new java.util.ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
