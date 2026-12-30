"""Store-scoped long-term memory HTTP API (specs/openapi/agent-python.json §9.4)."""
from __future__ import annotations

import logging
from datetime import datetime
from typing import Literal
from uuid import UUID

from fastapi import APIRouter, Depends, Header, Path, Query, Request
from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy.orm import Session

from app.api.deps import get_current_user, get_db_session
from app.core.auth import AuthenticatedUser
from app.core.errors import AppError, ErrorCode
from app.memory.service import MemoryService
from app.models.entities import AgentMemory
from app.observability.logging import log_event
from app.runtime.time_utils import isoformat_utc, to_db_utc
from app.schemas.envelope import success_response
from app.tools.java_client import JavaClientError

logger = logging.getLogger("shopops.memory")
router = APIRouter(prefix="/api/agent/memories", tags=["memories"])

MemoryType = Literal["STORE_PREFERENCE", "BAD_CASE_NOTE", "SESSION_NOTE"]
MemoryStatus = Literal["PROPOSED", "ACTIVE", "ARCHIVED"]
STORE_READ_ROLES = frozenset({"STORE_ADMIN", "OPS", "CS", "APPROVER"})
STORE_MANAGE_ROLES = frozenset({"STORE_ADMIN", "OPS"})


class MemoryCreateRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    store_id: UUID
    memory_type: MemoryType
    content: str = Field(min_length=1, max_length=4000)
    source_type: str = Field(min_length=1, max_length=32)
    source_id: str = Field(min_length=1, max_length=128)
    confidence: float = Field(ge=0, le=1)
    expires_at: datetime | None = None


class MemoryUpdateRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    content: str | None = Field(default=None, min_length=1, max_length=4000)
    status: MemoryStatus | None = None
    confidence: float | None = Field(default=None, ge=0, le=1)
    expires_at: datetime | None = None
    version: int = Field(ge=0)


def _trace_id(request: Request) -> str:
    return str(getattr(request.state, "trace_id", "") or "")


def _serialize(row: AgentMemory) -> dict[str, object]:
    return {
        "memory_id": row.id,
        "store_id": row.store_id,
        "memory_type": row.memory_type,
        "content": row.content,
        "source_type": row.source_type,
        "source_id": row.source_id,
        "confidence": float(row.confidence),
        "status": row.status,
        "expires_at": isoformat_utc(row.expires_at),
        "created_by": row.created_by,
        "updated_by": row.updated_by,
        "version": int(row.version),
        "deleted_at": isoformat_utc(row.deleted_at),
        "created_at": isoformat_utc(row.created_at),
        "updated_at": isoformat_utc(row.updated_at),
    }


def _audit(
    action: str,
    *,
    row: AgentMemory,
    actor_id: str,
    trace_id: str,
) -> None:
    log_event(
        logger,
        logging.INFO,
        "memory.audit",
        "agent memory operation",
        action=action,
        memory_id=row.id,
        store_id=row.store_id,
        actor_id=actor_id,
        trace_id=trace_id,
        memory_type=row.memory_type,
        status=row.status,
        version=int(row.version),
    )


async def _require_store_role(
    request: Request,
    *,
    user: AuthenticatedUser,
    store_id: str,
    manage: bool,
) -> None:
    try:
        decision = await request.app.state.java_client.check_authz(
            user_id=user.user_id,
            store_id=store_id,
            trace_id=_trace_id(request),
        )
    except JavaClientError as exc:
        raise AppError(
            exc.code,
            exc.message,
            http_status=exc.http_status,
            stage=exc.stage,
        ) from exc
    if not decision.allowed:
        raise AppError(
            ErrorCode.CROSS_STORE_ACCESS,
            "user is not an active member of the store",
            stage="memory_authz",
        )
    roles = {str(role).upper() for role in decision.roles}
    allowed = STORE_MANAGE_ROLES if manage else STORE_READ_ROLES
    if not roles.intersection(allowed):
        raise AppError(
            ErrorCode.FORBIDDEN,
            "role cannot perform this memory operation",
            stage="memory_authz",
        )


def _load_memory(service: MemoryService, memory_id: UUID) -> AgentMemory:
    row = service.get_any(memory_id=str(memory_id))
    if row is None:
        raise AppError(ErrorCode.NOT_FOUND, "memory not found", stage="memory")
    return row


@router.get("")
async def list_memories(
    request: Request,
    store_id: UUID = Query(...),
    memory_type: MemoryType | None = Query(default=None),
    status: MemoryStatus | None = Query(default=None),
    page: int = Query(default=1, ge=1),
    page_size: int = Query(default=20, ge=1, le=100),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
):
    store_key = str(store_id)
    await _require_store_role(request, user=user, store_id=store_key, manage=False)
    items, total = MemoryService(session).list_paged(
        store_id=store_key,
        memory_type=memory_type,
        status=status,
        page=page,
        page_size=page_size,
    )
    return success_response(
        request,
        {
            "items": [_serialize(row) for row in items],
            "total": total,
            "page": page,
            "page_size": page_size,
        },
    )


@router.post("")
async def create_memory(
    request: Request,
    body: MemoryCreateRequest,
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    _ = idempotency_key
    store_key = str(body.store_id)
    await _require_store_role(request, user=user, store_id=store_key, manage=True)
    row = MemoryService(session).create(
        store_id=store_key,
        memory_type=body.memory_type,
        content=body.content,
        source_type=body.source_type,
        source_id=body.source_id,
        confidence=body.confidence,
        created_by=user.user_id,
        status="PROPOSED",
        expires_at=to_db_utc(body.expires_at) if body.expires_at is not None else None,
    )
    session.commit()
    session.refresh(row)
    _audit("CREATE", row=row, actor_id=user.user_id, trace_id=_trace_id(request))
    return success_response(request, _serialize(row), status_code=201)


@router.get("/{id}")
async def get_memory(
    request: Request,
    id: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
):
    service = MemoryService(session)
    row = _load_memory(service, id)
    await _require_store_role(request, user=user, store_id=row.store_id, manage=False)
    return success_response(request, _serialize(row))


@router.patch("/{id}")
async def update_memory(
    request: Request,
    body: MemoryUpdateRequest,
    id: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    _ = idempotency_key
    service = MemoryService(session)
    existing = _load_memory(service, id)
    await _require_store_role(request, user=user, store_id=existing.store_id, manage=True)
    update_expires = "expires_at" in body.model_fields_set
    row = service.update(
        store_id=existing.store_id,
        memory_id=existing.id,
        expected_version=body.version,
        updated_by=user.user_id,
        content=body.content,
        status=body.status,
        confidence=body.confidence,
        expires_at=to_db_utc(body.expires_at) if body.expires_at is not None else None,
        update_expires_at=update_expires,
    )
    session.commit()
    session.refresh(row)
    _audit("UPDATE", row=row, actor_id=user.user_id, trace_id=_trace_id(request))
    return success_response(request, _serialize(row))


@router.delete("/{id}")
async def delete_memory(
    request: Request,
    id: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    _ = idempotency_key
    service = MemoryService(session)
    existing = _load_memory(service, id)
    await _require_store_role(request, user=user, store_id=existing.store_id, manage=True)
    row = service.soft_delete(
        store_id=existing.store_id,
        memory_id=existing.id,
        deleted_by=user.user_id,
    )
    session.commit()
    session.refresh(row)
    _audit("DELETE", row=row, actor_id=user.user_id, trace_id=_trace_id(request))
    return success_response(request, _serialize(row))
