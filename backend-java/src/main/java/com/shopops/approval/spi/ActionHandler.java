package com.shopops.approval.spi;

/**
 * T11 ActionHandler SPI. Implementations own domain tables, pending object writeback and business
 * outbox/audit; the approval core owns approval state, approval events, approval audit and approval
 * outbox. Production T11 intentionally registers no handlers (unavailable actions return 501).
 */
public interface ActionHandler {
    String actionType();

    PreHookResult preHook(ActionPreHookContext context);

    default void validateDecision(ActionDecisionContext context) {
    }

    default void onDecision(ActionDecisionContext context) {
    }

    ActionExecutionResult execute(ActionExecutionContext context);

    default void onExecutionFailed(ActionExecutionFailedContext context) {
    }
}
