package com.shopops.common.outbox;

/** Delivery abstraction for the outbox relay (RabbitMQ in production, fake in tests). */
public interface OutboxPublisher {
    void publish(OutboxEnvelope envelope);
}
