package com.shopops.common.outbox;

/**
 * Append-side skeleton for outbox_events. Publishing, rabbit delivery and retry workers are
 * intentionally left to later tasks (T11/T28).
 */
public interface OutboxEventService {
    String append(OutboxEventCommand command);
}
