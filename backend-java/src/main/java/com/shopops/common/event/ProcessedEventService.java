package com.shopops.common.event;

/**
 * Consumer idempotency skeleton using processed_events(event_id, consumer_name) unique key.
 */
public interface ProcessedEventService {
    boolean tryMarkProcessed(String eventId, String consumerName);
}
