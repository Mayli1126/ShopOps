"""Transactional helpers for events, checkpoints and legal state transitions."""
from __future__ import annotations

from datetime import datetime
from typing import Any

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from app.core.ids import new_uuid7_str
from app.models.entities import AgentCheckpoint, AgentRun, AgentRunEvent
from app.observability.redaction import redact_value
from app.runtime.state_machine import (
    SSE_EVENT_TYPES,
    TERMINAL_REASONS,
    IllegalTransitionError,
    assert_transition,
)
from app.runtime.time_utils import utc_now


def lock_run(session: Session, run_id: str) -> AgentRun | None:
    return session.execute(
        select(AgentRun).where(AgentRun.id == run_id).with_for_update()
    ).scalar_one_or_none()


def get_latest_checkpoint(session: Session, run_id: str) -> AgentCheckpoint | None:
    return session.execute(
        select(AgentCheckpoint)
        .where(AgentCheckpoint.run_id == run_id)
        .order_by(AgentCheckpoint.version.desc())
        .limit(1)
    ).scalar_one_or_none()


def latest_state(session: Session, run_id: str) -> dict[str, Any]:
    checkpoint = get_latest_checkpoint(session, run_id)
    if checkpoint is None or not isinstance(checkpoint.state_json, dict):
        return {}
    return dict(checkpoint.state_json)


def append_event(
    session: Session,
    *,
    run_id: str,
    event_type: str,
    payload: dict[str, Any],
    occurred_at: datetime | None = None,
    event_id: str | None = None,
) -> AgentRunEvent:
    if event_type not in SSE_EVENT_TYPES:
        raise ValueError(f"unsupported run event type: {event_type}")
    # Serialize sequence allocation on the parent run row (atomic seq increment).
    session.execute(select(AgentRun.id).where(AgentRun.id == run_id).with_for_update())
    current_max = session.execute(
        select(func.coalesce(func.max(AgentRunEvent.seq), 0)).where(AgentRunEvent.run_id == run_id)
    ).scalar_one()
    now = occurred_at or utc_now()
    safe_payload = redact_value(payload)
    if not isinstance(safe_payload, dict):
        safe_payload = {"value": safe_payload}
    event = AgentRunEvent(
        id=event_id or new_uuid7_str(),
        run_id=run_id,
        seq=int(current_max) + 1,
        event_type=event_type,
        payload_json=safe_payload,
        created_at=now,
        updated_at=now,
    )
    session.add(event)
    session.flush()
    return event


def save_checkpoint(
    session: Session,
    *,
    run_id: str,
    node: str,
    state: dict[str, Any],
    approval_id: str | None = None,
    wait_id: str | None = None,
) -> AgentCheckpoint:
    # Serialize checkpoint versions on the parent run row.
    session.execute(select(AgentRun.id).where(AgentRun.id == run_id).with_for_update())
    current_max = session.execute(
        select(func.coalesce(func.max(AgentCheckpoint.version), 0)).where(
            AgentCheckpoint.run_id == run_id
        )
    ).scalar_one()
    now = utc_now()
    safe_state = redact_value(state)
    if not isinstance(safe_state, dict):
        safe_state = {"value": safe_state}
    checkpoint = AgentCheckpoint(
        id=new_uuid7_str(),
        run_id=run_id,
        version=int(current_max) + 1,
        node=node,
        state_json=safe_state,
        approval_id=approval_id,
        wait_id=wait_id,
        created_at=now,
        updated_at=now,
    )
    session.add(checkpoint)
    session.flush()
    return checkpoint


def update_checkpoint_state(
    session: Session,
    checkpoint: AgentCheckpoint,
    state: dict[str, Any],
) -> AgentCheckpoint:
    safe_state = redact_value(state)
    checkpoint.state_json = safe_state if isinstance(safe_state, dict) else {"value": safe_state}
    checkpoint.updated_at = utc_now()
    session.flush()
    return checkpoint


def set_lease_metadata(
    session: Session,
    run: AgentRun,
    *,
    lease_owner: str | None,
    lease_until_epoch: float | None,
    heartbeat: bool = True,
) -> AgentCheckpoint | None:
    checkpoint = get_latest_checkpoint(session, run.id)
    if checkpoint is None:
        return None
    state = dict(checkpoint.state_json or {})
    if lease_owner is None:
        state.pop("lease_owner", None)
        state.pop("lease_until_epoch", None)
    else:
        state["lease_owner"] = lease_owner
        state["lease_until_epoch"] = lease_until_epoch
    if heartbeat:
        state["heartbeat_at_epoch"] = utc_now().timestamp()
    update_checkpoint_state(session, checkpoint, state)
    run.updated_at = utc_now()
    session.flush()
    return checkpoint


def transition_run(
    session: Session,
    run: AgentRun,
    target_status: str,
    *,
    payload: dict[str, Any] | None = None,
    node: str | None = None,
    state: dict[str, Any] | None = None,
    approval_id: str | None = None,
    wait_id: str | None = None,
    event_type: str | None = None,
    terminal_reason: str | None = None,
    error_code: str | None = None,
    error_message: str | None = None,
    progress: int | None = None,
    finished: bool | None = None,
    clear_lease: bool = False,
    event_payload_extra: dict[str, Any] | None = None,
) -> tuple[AgentRunEvent, AgentCheckpoint]:
    """Apply a legal state transition with event + checkpoint side effects."""
    current = run.status
    try:
        assert_transition(current, target_status)
    except IllegalTransitionError:
        raise
    now = utc_now()
    previous_checkpoint = get_latest_checkpoint(session, run.id)
    merged_state = dict(previous_checkpoint.state_json or {}) if previous_checkpoint else {}
    if state:
        merged_state.update(state)
    if clear_lease:
        merged_state.pop("lease_owner", None)
        merged_state.pop("lease_until_epoch", None)
    if terminal_reason is not None and terminal_reason not in TERMINAL_REASONS:
        raise ValueError(f"unsupported terminal_reason: {terminal_reason}")

    old_status = run.status
    run.status = target_status
    node_name = node or target_status.lower()
    run.current_node = node_name
    if progress is not None:
        run.progress = max(0, min(100, int(progress)))
    if target_status == "RUNNING" and run.started_at is None:
        run.started_at = now
    if terminal_reason is not None:
        run.terminal_reason = terminal_reason
    if error_code is not None:
        run.error_code = error_code
    if error_message is not None:
        run.error_message = error_message[:2000]
    is_terminal_target = target_status in {"SUCCEEDED", "FAILED", "MANUAL", "CANCELLED"}
    if finished is None:
        finished = is_terminal_target
    if finished and is_terminal_target:
        run.finished_at = now
    else:
        run.finished_at = None if not is_terminal_target else run.finished_at
    run.updated_at = now

    if event_type is None:
        if target_status == "SUCCEEDED":
            event_type = "run.completed"
        elif target_status == "FAILED":
            event_type = "run.failed"
        else:
            event_type = "run.status"
    merged_payload: dict[str, Any] = {
        "from": old_status,
        "to": target_status,
        "node": node_name,
    }
    if terminal_reason:
        merged_payload["terminal_reason"] = terminal_reason
    if error_code:
        merged_payload["error_code"] = error_code
    if payload:
        merged_payload.update(payload)
    if event_payload_extra:
        merged_payload.update(event_payload_extra)

    event = append_event(
        session,
        run_id=run.id,
        event_type=event_type,
        payload=merged_payload,
        occurred_at=now,
    )
    checkpoint = save_checkpoint(
        session,
        run_id=run.id,
        node=node_name,
        state=merged_state,
        approval_id=approval_id,
        wait_id=wait_id,
    )
    session.flush()
    return event, checkpoint
