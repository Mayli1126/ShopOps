"""Periodic scanner: lease reclaim, active timeout, max lifecycle, wait expiry (T21)."""
from __future__ import annotations

from datetime import datetime, timedelta
from typing import Any

from sqlalchemy import and_, or_, select, update
from sqlalchemy.orm import Session, sessionmaker

from app.core.error_codes import ErrorCode
from app.models.entities import AgentRun, AgentRunCredential, AgentRunWait
from app.observability.redaction import redact_value
from app.runtime.state_machine import TERMINAL_STATES, WAITING_STATES, is_terminal
from app.runtime.time_utils import utc_now
from app.runtime.transitions import (
    append_event,
    get_latest_checkpoint,
    latest_state,
    lock_run,
    save_checkpoint,
    set_lease_metadata,
    transition_run,
)


class RuntimeScheduler:
    def __init__(self, *, settings: Any, session_factory: sessionmaker[Session]) -> None:
        self.settings = settings
        self.session_factory = session_factory

    def _cancel_waits(self, session: Session, run_id: str, *, status: str = "CANCELLED") -> None:
        now = utc_now()
        session.execute(
            update(AgentRunWait)
            .where(AgentRunWait.run_id == run_id, AgentRunWait.status == "WAITING")
            .values(status=status, updated_at=now)
        )

    def _terminate_run(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        target_status: str,
        terminal_reason: str,
        error_code: str | None,
        message: str,
        payload: dict[str, Any],
    ) -> None:
        if is_terminal(run.status):
            return
        if run.status == "PENDING":
            transition_run(
                session, run, "RUNNING",
                payload={"trigger": "scheduler_recovery"},
                node="running",
                state=state,
                clear_lease=True,
            )
        if run.status == "RESUMING":
            transition_run(
                session, run, "RUNNING",
                payload={"trigger": "scheduler_recovery"},
                node="running",
                state=state,
                clear_lease=True,
            )
        if run.status in WAITING_STATES:
            target_status = "MANUAL"
        transition_run(
            session,
            run,
            target_status,
            payload=payload,
            node=target_status.lower(),
            state=state,
            terminal_reason=terminal_reason,
            error_code=error_code,
            error_message=message,
            clear_lease=True,
        )
        self._cancel_waits(session, run.id)

    # ------------------------------------------------------- wait expiry/timer
    def scan_wait_expiry(self, now: datetime | None = None) -> int:
        current = now or utc_now()
        handled = 0
        with self.session_factory() as session:
            wait_ids = session.execute(
                select(AgentRunWait.id)
                .where(
                    AgentRunWait.status == "WAITING",
                    AgentRunWait.expires_at.is_not(None),
                    AgentRunWait.expires_at <= current,
                )
                .limit(100)
            ).scalars().all()
            for wait_id in wait_ids:
                wait = session.execute(
                    select(AgentRunWait).where(AgentRunWait.id == wait_id).with_for_update()
                ).scalar_one_or_none()
                if wait is None or wait.status != "WAITING":
                    continue
                run = lock_run(session, wait.run_id)
                if run is None or is_terminal(run.status):
                    wait.status = "EXPIRED"
                    wait.updated_at = current
                    handled += 1
                    continue
                wait.status = "EXPIRED"
                wait.updated_at = current
                if run.status not in WAITING_STATES:
                    handled += 1
                    continue
                state = latest_state(session, run.id)
                if wait.wait_type in {"APPROVAL", "CONFIRMATION"}:
                    resume_event = {
                        "event_type": "approval.expired",
                        "source": "scheduler",
                        "wait_id": wait.id,
                        "payload": {
                            "approval_id": wait.correlation_key,
                            "approval_mode": wait.wait_type,
                            "status": "EXPIRED",
                        },
                    }
                else:
                    resume_event = {
                        "event_type": "wait.expired",
                        "source": "scheduler",
                        "wait_id": wait.id,
                        "payload": {"wait_event_type": wait.event_type, "correlation_key": wait.correlation_key},
                    }
                state["resume_event"] = resume_event
                pending = state.get("pending_approval")
                if isinstance(pending, dict) and pending:
                    state["waiting_tool_call"] = pending
                    state["pending_approval"] = None
                state["pending_wait"] = None
                transition_run(
                    session,
                    run,
                    "RESUMING",
                    payload={
                        "trigger": "wait_expired",
                        "wait_id": wait.id,
                        "event_type": resume_event["event_type"],
                    },
                    node="resuming",
                    state=state,
                    clear_lease=True,
                )
                handled += 1
            session.commit()
        return handled

    def scan_missed_events(self, now: datetime | None = None) -> int:
        """Fallback for WAITING_EVENT waits without an expiry timestamp."""
        current = now or utc_now()
        cutoff = current - timedelta(seconds=int(self.settings.agent_active_timeout_seconds))
        handled = 0
        with self.session_factory() as session:
            wait_ids = session.execute(
                select(AgentRunWait.id)
                .where(
                    AgentRunWait.status == "WAITING",
                    AgentRunWait.wait_type == "EVENT",
                    AgentRunWait.expires_at.is_(None),
                    AgentRunWait.created_at <= cutoff,
                )
                .limit(100)
            ).scalars().all()
            for wait_id in wait_ids:
                wait = session.execute(
                    select(AgentRunWait).where(AgentRunWait.id == wait_id).with_for_update()
                ).scalar_one_or_none()
                if wait is None or wait.status != "WAITING":
                    continue
                run = lock_run(session, wait.run_id)
                if run is None or is_terminal(run.status):
                    wait.status = "EXPIRED"
                    wait.updated_at = current
                    handled += 1
                    continue
                wait.status = "EXPIRED"
                wait.updated_at = current
                if run.status in WAITING_STATES:
                    state = latest_state(session, run.id)
                    state["resume_event"] = {
                        "event_type": "wait.expired",
                        "source": "scheduler_missed_event",
                        "wait_id": wait.id,
                        "payload": {"wait_event_type": wait.event_type, "correlation_key": wait.correlation_key},
                    }
                    transition_run(
                        session,
                        run,
                        "RESUMING",
                        payload={"trigger": "missed_event_fallback", "wait_id": wait.id},
                        node="resuming",
                        state=state,
                        clear_lease=True,
                    )
                handled += 1
            session.commit()
        return handled

    # ---------------------------------------------------------- delegation TTL
    def scan_delegation_expired(self, now: datetime | None = None) -> int:
        current = now or utc_now()
        handled = 0
        with self.session_factory() as session:
            run_ids = session.execute(
                select(AgentRun.id)
                .join(AgentRunCredential, AgentRunCredential.run_id == AgentRun.id)
                .where(
                    AgentRun.status.not_in(tuple(TERMINAL_STATES)),
                    AgentRunCredential.token_expires_at <= current,
                )
                .limit(100)
            ).scalars().all()
            for run_id in run_ids:
                run = lock_run(session, run_id)
                if run is None or is_terminal(run.status):
                    continue
                state = latest_state(session, run.id)
                self._terminate_run(
                    session,
                    run,
                    state,
                    target_status="FAILED",
                    terminal_reason="DELEGATION_EXPIRED",
                    error_code=ErrorCode.DELEGATION_EXPIRED.value,
                    message="run delegation credential has expired",
                    payload={"trigger": "delegation_expired"},
                )
                handled += 1
            session.commit()
        return handled

    # ---------------------------------------------------------- max lifecycle
    def scan_max_run_hours(self, now: datetime | None = None) -> int:
        current = now or utc_now()
        cutoff = current - timedelta(hours=int(self.settings.agent_max_run_hours))
        handled = 0
        with self.session_factory() as session:
            run_ids = session.execute(
                select(AgentRun.id)
                .where(
                    AgentRun.status.not_in(tuple(TERMINAL_STATES)),
                    AgentRun.created_at <= cutoff,
                )
                .limit(100)
            ).scalars().all()
            for run_id in run_ids:
                run = lock_run(session, run_id)
                if run is None or is_terminal(run.status):
                    continue
                state = latest_state(session, run.id)
                self._terminate_run(
                    session,
                    run,
                    state,
                    target_status="FAILED",
                    terminal_reason="TIMEOUT",
                    error_code=None,
                    message="run exceeded maximum lifecycle duration",
                    payload={"trigger": "max_run_hours"},
                )
                handled += 1
            session.commit()
        return handled

    # -------------------------------------------------------- lease / active TTL
    def scan_expired_leases(self, now: datetime | None = None) -> int:
        """Clear stale lease metadata so a worker can reclaim RUNNING/RESUMING runs."""
        current = now or utc_now()
        handled = 0
        with self.session_factory() as session:
            rows = session.execute(
                select(AgentRun).where(AgentRun.status.in_(("RUNNING", "RESUMING")))
            ).scalars().all()
            for row in rows:
                run = lock_run(session, row.id)
                if run is None or is_terminal(run.status):
                    continue
                state = latest_state(session, run.id)
                lease_until = state.get("lease_until_epoch")
                if lease_until is None:
                    continue
                try:
                    expired = float(lease_until) <= current.timestamp()
                except (TypeError, ValueError):
                    expired = True
                if not expired:
                    continue
                set_lease_metadata(
                    session, run,
                    lease_owner=None,
                    lease_until_epoch=None,
                    heartbeat=False,
                )
                append_event(
                    session,
                    run_id=run.id,
                    event_type="agent.step",
                    payload={"trigger": "lease_reclaim_ready"},
                    occurred_at=current,
                )
                handled += 1
            session.commit()
        return handled

    def scan_active_timeouts(self, now: datetime | None = None) -> int:
        current = now or utc_now()
        timeout_seconds = float(self.settings.agent_active_timeout_seconds)
        handled = 0
        with self.session_factory() as session:
            rows = session.execute(
                select(AgentRun).where(AgentRun.status.in_(("RUNNING", "VERIFYING")))
            ).scalars().all()
            for row in rows:
                run = lock_run(session, row.id)
                if run is None or is_terminal(run.status):
                    continue
                state = latest_state(session, run.id)
                active_started = state.get("active_started_at_epoch")
                if active_started is None:
                    continue
                try:
                    elapsed = current.timestamp() - float(active_started)
                except (TypeError, ValueError):
                    continue
                if elapsed <= timeout_seconds:
                    continue
                transition_run(
                    session,
                    run,
                    "FAILED",
                    payload={"trigger": "active_timeout", "elapsed_seconds": int(elapsed)},
                    node="failed",
                    state=state,
                    terminal_reason="TIMEOUT",
                    error_code=None,
                    error_message="run exceeded active execution timeout",
                    clear_lease=True,
                )
                handled += 1
            session.commit()
        return handled

    def run_once(self, now: datetime | None = None) -> dict[str, int]:
        current = now or utc_now()
        return {
            "wait_expiry": self.scan_wait_expiry(current),
            "missed_events": self.scan_missed_events(current),
            "delegation_expired": self.scan_delegation_expired(current),
            "max_run_hours": self.scan_max_run_hours(current),
            "expired_leases": self.scan_expired_leases(current),
            "active_timeouts": self.scan_active_timeouts(current),
        }
