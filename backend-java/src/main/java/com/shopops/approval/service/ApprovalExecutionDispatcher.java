package com.shopops.approval.service;

import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import com.shopops.common.event.ProcessedEventService;
import com.shopops.common.trace.TraceContextScope;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * Dispatcher entry points for approval execution: synchronous fast path after a decision commit,
 * scheduled due scan/retry, and idempotent decision-event consumption via processed_events with
 * consumer_name=approval-executor.
 */
@Service
public class ApprovalExecutionDispatcher {
    public static final String CONSUMER_NAME = "approval-executor";

    private final ApprovalExecutionService executionService;
    private final ProcessedEventService processedEventService;

    public ApprovalExecutionDispatcher(ApprovalExecutionService executionService,
                                       ProcessedEventService processedEventService) {
        this.executionService = executionService;
        this.processedEventService = processedEventService;
    }

    public ApprovalExecutionService.DispatchResult dispatch(String approvalId, LocalDateTime now) {
        return executionService.dispatch(approvalId, now);
    }

    public int scanDueExecutions(LocalDateTime now) {
        return executionService.scanDueExecutions(now);
    }

    /**
     * Consumes a delivered approval.decided event. The first delivery for an event_id runs the
     * state-machine dispatch; duplicates are ignored via processed_events. The approval row lock
     * and version CAS remain the authoritative duplicate-execution guard.
     */
    public EventDispatchResult handleDecisionEvent(String eventId, String approvalId,
                                                   LocalDateTime now) {
        if (eventId == null || eventId.isBlank() || approvalId == null || approvalId.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "eventId/approvalId 不能为空",
                    Map.of("field", "eventId"));
        }
        try (TraceContextScope ignored = TraceContextScope.ensure("approval-event-consumer")) {
            boolean first = processedEventService.tryMarkProcessed(eventId, CONSUMER_NAME);
            if (!first) {
                return new EventDispatchResult(false, null);
            }
            return new EventDispatchResult(true, executionService.dispatch(approvalId, now));
        }
    }

    public record EventDispatchResult(boolean firstDelivery,
                                      ApprovalExecutionService.DispatchResult dispatchResult) {
    }
}
