"""Agent runtime HTTP APIs: chat/runs/cancel/resume/SSE/trace/checkpoints (T21)."""
from __future__ import annotations

import asyncio
import json
from datetime import datetime
from typing import Literal
from uuid import UUID

from fastapi import APIRouter, Depends, Header, Path, Query, Request
from fastapi.responses import StreamingResponse
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.api.deps import (
    bearer_token_from_request,
    get_current_user,
    get_db_session,
)
from app.core.auth import AuthenticatedUser
from app.core.errors import AppError, ErrorCode
from app.models.entities import AgentRun, AgentRunEvent
from app.runtime.credentials import token_cipher_from_settings
from app.runtime.run_service import RunService
from app.runtime.state_machine import TERMINAL_STATES
from app.schemas.envelope import success_response
from app.schemas.runtime import ChatRequest, RunCreateRequest, RunStatus

router = APIRouter(prefix="/api/agent", tags=["runs"])


def _run_service(request: Request) -> RunService:
    state = request.app.state
    return RunService(
        settings=state.settings,
        registry=state.tool_registry,
        java_client=state.java_client,
        token_cipher=token_cipher_from_settings(state.settings),
        model_gateway=getattr(state, "model_gateway", None),
    )


def _trace_id(request: Request) -> str:
    return str(getattr(request.state, "trace_id", "") or "")


def _load_run(session: Session, run_id: UUID) -> AgentRun:
    run = session.get(AgentRun, str(run_id))
    if run is None:
        raise AppError(ErrorCode.NOT_FOUND, "run not found", stage="runs")
    return run


@router.post("/runs")
async def create_run(
    request: Request,
    body: RunCreateRequest,
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    service = _run_service(request)
    run, _ = await service.create_run(
        session,
        user=user,
        user_jwt=bearer_token_from_request(request),
        trace_id=_trace_id(request),
        idempotency_key=idempotency_key,
        request=body,
    )
    return success_response(
        request,
        {"run_id": run.id, "status": run.status, "trace_id": run.trace_id},
        status_code=202,
    )


@router.post("/chat")
async def create_chat_run(
    request: Request,
    body: ChatRequest,
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    service = _run_service(request)
    run, _ = await service.create_run(
        session,
        user=user,
        user_jwt=bearer_token_from_request(request),
        trace_id=_trace_id(request),
        idempotency_key=idempotency_key,
        request=body,
    )
    return success_response(request, {"run_id": run.id}, status_code=202)


@router.get("/runs")
async def list_runs(
    request: Request,
    store_id: UUID | None = Query(default=None),
    status: RunStatus | None = Query(default=None),
    conversation_id: UUID | None = Query(default=None),
    from_dt: datetime | None = Query(default=None, alias="from"),
    to_dt: datetime | None = Query(default=None, alias="to"),
    page: int = Query(default=1, ge=1),
    page_size: int = Query(default=20, ge=1, le=100),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
):
    service = _run_service(request)
    include_store_wide = False
    store_filter = str(store_id) if store_id else None
    if store_filter:
        await service.access.check_store(
            user=user,
            store_id=store_filter,
            trace_id=_trace_id(request),
        )
        include_store_wide = True
    runs, total = service.list_runs(
        session,
        user_id=user.user_id,
        store_id=store_filter,
        status=status,
        conversation_id=str(conversation_id) if conversation_id else None,
        from_dt=from_dt,
        to_dt=to_dt,
        page=page,
        page_size=page_size,
        include_store_wide=include_store_wide,
    )
    return success_response(
        request,
        {
            "items": [service.run_summary(run) for run in runs],
            "total": total,
            "page": page,
            "page_size": page_size,
        },
    )


@router.get("/runs/{runId}")
async def get_run(
    request: Request,
    runId: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
):
    run = _load_run(session, runId)
    service = _run_service(request)
    await service.access.ensure_run_access(run=run, user=user, trace_id=_trace_id(request))
    return success_response(request, service.run_detail(session, run))


def _resolve_last_seq(session: Session, run_id: str, last_event_id: str | None) -> int:
    if not last_event_id:
        return 0
    candidate = last_event_id.strip()
    if not candidate:
        return 0
    row = session.execute(
        select(AgentRunEvent).where(
            AgentRunEvent.run_id == run_id,
            AgentRunEvent.id == candidate,
        )
    ).scalar_one_or_none()
    if row is not None:
        return int(row.seq)
    if candidate.isdigit():
        return int(candidate)
    return 0


@router.get("/runs/{runId}/events")
async def stream_run_events(
    request: Request,
    runId: UUID = Path(...),
    last_event_id: str | None = Header(default=None, alias="Last-Event-ID"),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
):
    run_id = str(runId)
    run = _load_run(session, runId)
    service = _run_service(request)
    await service.access.ensure_run_access(run=run, user=user, trace_id=_trace_id(request))
    last_seq = _resolve_last_seq(session, run_id, last_event_id)
    session_factory = request.app.state.session_factory

    def _poll_events(after_seq: int) -> tuple[str, list[dict]]:
        with session_factory() as stream_session:
            current_run = stream_session.get(AgentRun, run_id)
            rows = stream_session.execute(
                select(AgentRunEvent)
                .where(AgentRunEvent.run_id == run_id, AgentRunEvent.seq > after_seq)
                .order_by(AgentRunEvent.seq.asc())
            ).scalars().all()
            current_status = current_run.status if current_run is not None else "FAILED"
            payloads = [
                (int(event.seq), event.event_type, event.id, service.sse_event_payload(event))
                for event in rows
            ]
            return current_status, payloads

    async def event_stream():
        current_seq = last_seq
        idle_ticks = 0
        while True:
            status, events = await asyncio.to_thread(_poll_events, current_seq)
            for seq_val, event_type, event_id, data in events:
                yield (
                    f"event: {event_type}\n"
                    f"id: {event_id}\n"
                    f"data: {json.dumps(data, ensure_ascii=False, separators=(',', ':'))}\n\n"
                )
                current_seq = seq_val
            if status in TERMINAL_STATES and not events:
                break
            if events:
                idle_ticks = 0
                continue
            await asyncio.sleep(0.5)
            idle_ticks += 1
            if idle_ticks >= 20:
                idle_ticks = 0
                yield ": heartbeat\n\n"

    return StreamingResponse(
        event_stream(),
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "X-Accel-Buffering": "no",
        },
    )


@router.post("/runs/{runId}/cancel")
async def cancel_run(
    request: Request,
    runId: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    run = _load_run(session, runId)
    service = _run_service(request)
    await service.access.ensure_run_access(run=run, user=user, trace_id=_trace_id(request))
    cancelled, actions, message = await service.cancel_run(
        session,
        run.id,
        trace_id=_trace_id(request),
    )
    return success_response(
        request,
        {
            "run_id": cancelled.id,
            "status": cancelled.status,
            "executed_actions": actions,
            "unrollbackable_actions": actions,
            "message": message,
        },
    )


@router.post("/runs/{runId}/resume")
async def resume_run(
    request: Request,
    runId: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    service = _run_service(request)
    run = await service.resume_run(
        session,
        run_id=str(runId),
        user=user,
        trace_id=_trace_id(request),
    )
    return success_response(
        request,
        {"run_id": run.id, "status": run.status},
        status_code=202,
    )


@router.get("/runs/{runId}/trace")
async def get_trace(
    request: Request,
    runId: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
):
    run = _load_run(session, runId)
    service = _run_service(request)
    await service.access.ensure_run_access(run=run, user=user, trace_id=_trace_id(request))
    return success_response(request, service.trace(session, run))


@router.get("/runs/{runId}/checkpoints")
async def get_checkpoints(
    request: Request,
    runId: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
):
    run = _load_run(session, runId)
    service = _run_service(request)
    await service.access.ensure_run_access(run=run, user=user, trace_id=_trace_id(request))
    return success_response(request, {"items": service.checkpoints(session, run.id)})
