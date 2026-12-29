package com.shopops.common.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.trace.TraceContextScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Date;

/** Durable RabbitMQ publisher for ShopOpsEventEnvelope messages (at-least-once). */
@Component
@ConditionalOnProperty(prefix = "shopops.outbox.publisher", name = "mode",
        havingValue = "rabbit", matchIfMissing = true)
public class RabbitOutboxPublisher implements OutboxPublisher {
    private static final Logger log = LoggerFactory.getLogger(RabbitOutboxPublisher.class);

    private final RabbitTemplate rabbitTemplate;
    private final AmqpAdmin amqpAdmin;
    private final ObjectMapper objectMapper;
    private final String exchangeName;
    private final String queueName;
    private final String routingKey;
    private volatile boolean declared;

    public RabbitOutboxPublisher(RabbitTemplate rabbitTemplate,
                                 AmqpAdmin amqpAdmin,
                                 ObjectMapper objectMapper,
                                 @Value("${shopops.outbox.exchange:shopops.events}")
                                 String exchangeName,
                                 @Value("${shopops.outbox.agent-queue:shopops.agent.events}")
                                 String queueName,
                                 @Value("${shopops.outbox.agent-routing-key:#}")
                                 String routingKey) {
        this.rabbitTemplate = rabbitTemplate;
        this.amqpAdmin = amqpAdmin;
        this.objectMapper = objectMapper;
        this.exchangeName = exchangeName;
        this.queueName = queueName;
        this.routingKey = routingKey;
    }

    @Override
    public void publish(OutboxEnvelope envelope) {
        try (TraceContextScope ignored = TraceContextScope.openWithTrace(envelope.traceId())) {
            ensureDeclared();
            try {
                String body = objectMapper.writeValueAsString(envelope.toMap());
                Message message = MessageBuilder.withBody(body.getBytes(StandardCharsets.UTF_8))
                        .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                        .setContentEncoding(StandardCharsets.UTF_8.name())
                        .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                        .setMessageId(envelope.eventId())
                        .setCorrelationId(envelope.traceId())
                        .setTimestamp(new Date())
                        .build();
                rabbitTemplate.send(exchangeName, envelope.eventType(), message);
            } catch (Exception ex) {
                declared = false;
                throw new IllegalStateException("RabbitMQ publish failed", ex);
            }
        }
    }

    private void ensureDeclared() {
        if (declared) {
            return;
        }
        synchronized (this) {
            if (declared) {
                return;
            }
            TopicExchange exchange = new TopicExchange(exchangeName, true, false);
            Queue queue = QueueBuilder.durable(queueName).build();
            Binding binding = BindingBuilder.bind(queue).to(exchange).with(routingKey);
            amqpAdmin.declareExchange(exchange);
            amqpAdmin.declareQueue(queue);
            amqpAdmin.declareBinding(binding);
            declared = true;
            log.info("Outbox RabbitMQ topology declared: exchange={} queue={} routingKey={}",
                    exchangeName, queueName, routingKey);
        }
    }
}
