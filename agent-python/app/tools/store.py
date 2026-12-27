"""SQLAlchemy-backed tool-call trace store."""
from __future__ import annotations

from datetime import datetime
from typing import Any

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.models.entities import AgentToolCall
from app.tools.contracts import StoredToolCall


def _to_stored(row: AgentToolCall) -> StoredToolCall:
    return StoredToolCall(
        id=row.id,
        run_id=row.run_id,
        step_no=row.step_no,
        agent_name=row.agent_name,
        tool_name=row.tool_name,
        call_id=row.call_id,
        idempotency_key=row.idempotency_key,
        args_hash=row.args_hash,
        args_json_redacted=row.args_json_redacted,
        result_json_redacted=row.result_json_redacted,
        status=row.status,
        error_code=row.error_code,
        approval_id=row.approval_id,
        duration_ms=row.duration_ms,
        finished_at=row.finished_at,
        created_at=row.created_at,
        updated_at=row.updated_at,
    )


class SessionToolCallStore:
    """Persists agent_tool_calls using the caller's transactional Session."""

    def __init__(self, session: Session) -> None:
        self.session = session

    def find_by_call(self, run_id: str, call_id: str) -> StoredToolCall | None:
        row = self.session.execute(
            select(AgentToolCall)
            .where(AgentToolCall.run_id == run_id, AgentToolCall.call_id == call_id)
            .order_by(AgentToolCall.created_at.desc())
            .limit(1)
        ).scalar_one_or_none()
        return _to_stored(row) if row is not None else None

    def insert_call(self, record: StoredToolCall) -> None:
        row = AgentToolCall(
            id=record.id,
            run_id=record.run_id,
            step_no=record.step_no,
            agent_name=record.agent_name,
            tool_name=record.tool_name,
            call_id=record.call_id,
            idempotency_key=record.idempotency_key,
            args_hash=record.args_hash,
            args_json_redacted=record.args_json_redacted,
            result_json_redacted=record.result_json_redacted,
            status=record.status,
            error_code=record.error_code,
            approval_id=record.approval_id,
            duration_ms=record.duration_ms,
            finished_at=record.finished_at,
            created_at=record.created_at,
            updated_at=record.updated_at,
        )
        self.session.add(row)
        self.session.flush()

    def finish_call(
        self,
        record_id: str,
        *,
        status: str,
        result_json_redacted: Any | None,
        error_code: str | None,
        approval_id: str | None,
        duration_ms: int,
        finished_at: datetime,
        updated_at: datetime,
    ) -> None:
        row = self.session.get(AgentToolCall, record_id)
        if row is None:
            return
        row.status = status
        row.result_json_redacted = result_json_redacted
        row.error_code = error_code
        row.approval_id = approval_id
        row.duration_ms = duration_ms
        row.finished_at = finished_at
        row.updated_at = updated_at
        self.session.flush()
