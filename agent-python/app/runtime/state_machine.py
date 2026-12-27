"""Agent run state machine matching `specs/state-machines/agent-states.json` (v2.1)."""
from __future__ import annotations

from app.core.errors import AppError, ErrorCode

RUN_STATES = (
    "PENDING",
    "RUNNING",
    "WAITING_APPROVAL",
    "WAITING_CONFIRMATION",
    "WAITING_EVENT",
    "VERIFYING",
    "RESUMING",
    "SUCCEEDED",
    "FAILED",
    "MANUAL",
    "CANCELLED",
)
TERMINAL_STATES = frozenset({"SUCCEEDED", "FAILED", "MANUAL", "CANCELLED"})
WAITING_STATES = frozenset({"WAITING_APPROVAL", "WAITING_CONFIRMATION", "WAITING_EVENT"})
ACTIVE_STATES = frozenset({"RUNNING", "VERIFYING"})

ALLOWED_TRANSITIONS: dict[str, frozenset[str]] = {
    "PENDING": frozenset({"RUNNING", "CANCELLED"}),
    "RUNNING": frozenset(
        {"WAITING_APPROVAL", "WAITING_CONFIRMATION", "WAITING_EVENT", "VERIFYING", "SUCCEEDED", "FAILED", "MANUAL", "CANCELLED"}
    ),
    "WAITING_APPROVAL": frozenset({"RESUMING", "MANUAL", "CANCELLED"}),
    "WAITING_CONFIRMATION": frozenset({"RESUMING", "MANUAL", "CANCELLED"}),
    "WAITING_EVENT": frozenset({"RESUMING", "MANUAL", "CANCELLED"}),
    "VERIFYING": frozenset({"RUNNING", "WAITING_EVENT", "SUCCEEDED", "FAILED", "MANUAL", "CANCELLED"}),
    "RESUMING": frozenset({"RUNNING", "CANCELLED"}),
    "SUCCEEDED": frozenset(),
    "FAILED": frozenset(),
    "MANUAL": frozenset(),
    "CANCELLED": frozenset(),
}

TERMINAL_REASONS = frozenset(
    {
        "TASK_COMPLETED",
        "APPROVAL_REJECTED",
        "APPROVAL_EXPIRED",
        "APPROVAL_REVISION_REQUESTED",
        "MANUAL_TAKEOVER",
        "USER_CANCELLED",
        "TIMEOUT",
        "DELEGATION_EXPIRED",
        "MODEL_FAILED",
        "TOOL_FAILED",
        "VERIFY_FAILED",
        "REPLAN_EXHAUSTED",
        "BUDGET_EXCEEDED",
        "LOOP_DETECTED",
    }
)

SSE_EVENT_TYPES = frozenset(
    {
        "run.created",
        "run.status",
        "agent.step",
        "model.delta",
        "tool.call",
        "tool.result",
        "hitl.required",
        "run.completed",
        "run.failed",
        "heartbeat",
    }
)


class IllegalTransitionError(AppError):
    def __init__(self, current: str, target: str) -> None:
        super().__init__(
            ErrorCode.STATE_CONFLICT,
            f"illegal run state transition: {current} -> {target}",
            stage="state_machine",
        )
        self.current = current
        self.target = target


def is_terminal(status: str) -> bool:
    return status in TERMINAL_STATES


def assert_transition(current: str, target: str) -> None:
    if current not in ALLOWED_TRANSITIONS or target not in ALLOWED_TRANSITIONS:
        raise IllegalTransitionError(current, target)
    if target not in ALLOWED_TRANSITIONS[current]:
        raise IllegalTransitionError(current, target)
