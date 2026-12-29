package com.shopops.common.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.logging.LogSanitizer;
import com.shopops.common.trace.TraceContextScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/** Minimal at-least-once outbox relay: polls PENDING rows, row-locks, publishes, marks status. */
@Service
public class OutboxRelayService {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelayService.class);

    private final OutboxRelayRepository repository;
    private final OutboxPublisher publisher;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final boolean enabled;
    private final int batchSize;
    private final long initialBackoffSeconds;
    private final long maxBackoffSeconds;

    public OutboxRelayService(OutboxRelayRepository repository,
                              OutboxPublisher publisher,
                              ObjectMapper objectMapper,
                              PlatformTransactionManager transactionManager,
                              @Value("${shopops.outbox.relay.enabled:true}") boolean enabled,
                              @Value("${shopops.outbox.relay.batch-size:100}") int batchSize,
                              @Value("${shopops.outbox.relay.initial-backoff-seconds:5}")
                              long initialBackoffSeconds,
                              @Value("${shopops.outbox.relay.max-backoff-seconds:300}")
                              long maxBackoffSeconds) {
        this.repository = repository;
        this.publisher = publisher;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.enabled = enabled;
        this.batchSize = Math.max(1, Math.min(batchSize, 1000));
        this.initialBackoffSeconds = Math.max(1L, initialBackoffSeconds);
        this.maxBackoffSeconds = Math.max(this.initialBackoffSeconds, maxBackoffSeconds);
    }

    @Scheduled(fixedDelayString = "${shopops.outbox.relay.interval-ms:2000}",
            initialDelayString = "${shopops.outbox.relay.initial-delay-ms:2000}")
    public void scheduledRelay() {
        if (!enabled) {
            return;
        }
        try (TraceContextScope ignored = TraceContextScope.ensure("sched-outbox-relay")) {
            try {
                relayOnce();
            } catch (RuntimeException ex) {
                log.warn("Outbox relay batch failed: {}", safeMessage(ex));
            }
        }
    }

    /** Processes one due batch; explicitly callable by tests and operations tooling. */
    public int relayOnce() {
        try (TraceContextScope ignored = TraceContextScope.ensure("outbox-relay")) {
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            List<String> ids = repository.listDueIds(now, batchSize);
            int published = 0;
            for (String id : ids) {
                try {
                    if (relayOne(id)) {
                        published++;
                    }
                } catch (RuntimeException ex) {
                    log.warn("Outbox relay row {} failed: {}", id, safeMessage(ex));
                }
            }
            return published;
        }
    }

    private boolean relayOne(String id) {
        Boolean result = transactionTemplate.execute(tx -> {
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            OutboxEventRow row = repository.lockById(id).orElse(null);
            if (row == null || !"PENDING".equals(row.status())) {
                return false;
            }
            if (row.nextAttemptAt() != null && row.nextAttemptAt().isAfter(now)) {
                return false;
            }
            String eventTrace = row.traceId() == null || row.traceId().isBlank()
                    ? row.eventId() : row.traceId();
            try (TraceContextScope ignored = TraceContextScope.openWithTrace(eventTrace)) {
                OutboxEnvelope envelope;
                try {
                    envelope = OutboxEnvelope.from(row, objectMapper);
                } catch (RuntimeException ex) {
                    recordFailure(row, now, ex);
                    return false;
                }
                try {
                    publisher.publish(envelope);
                    int updated = repository.markPublished(id, now);
                    if (updated == 1) {
                        return true;
                    }
                    return false;
                } catch (RuntimeException ex) {
                    recordFailure(row, now, ex);
                    return false;
                }
            }
        });
        return Boolean.TRUE.equals(result);
    }

    private void recordFailure(OutboxEventRow row, LocalDateTime now, RuntimeException ex) {
        int retryCount = row.retryCount() + 1;
        long backoff = backoffSeconds(retryCount);
        LocalDateTime nextAttempt = now.plusSeconds(backoff);
        repository.markFailed(row.id(), retryCount, nextAttempt, safeMessage(ex), now);
    }

    private long backoffSeconds(int retryCount) {
        long delay = initialBackoffSeconds;
        for (int i = 1; i < retryCount; i++) {
            if (delay >= maxBackoffSeconds / 2) {
                return maxBackoffSeconds;
            }
            delay = delay * 2;
        }
        return Math.min(maxBackoffSeconds, delay);
    }

    private static String safeMessage(Throwable ex) {
        String message = ex.getMessage();
        if (message == null || message.isBlank()) {
            message = ex.getClass().getSimpleName();
        }
        String flattened = LogSanitizer.sanitizeMessage(message)
                .replaceAll("[\\r\\n\\t]+", " ").trim();
        return flattened.length() > 1024 ? flattened.substring(0, 1024) : flattened;
    }
}
