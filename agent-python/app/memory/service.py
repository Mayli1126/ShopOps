"""Minimal agent_memories service: read/write/soft-delete/version/store isolation (T21)."""
from __future__ import annotations

from datetime import datetime
from decimal import Decimal

from sqlalchemy import func, select, update
from sqlalchemy.orm import Session

from app.core.errors import AppError, ErrorCode
from app.core.ids import new_uuid7_str
from app.models.entities import AgentMemory
from app.runtime.time_utils import utc_now

MEMORY_TYPES = frozenset({"STORE_PREFERENCE", "BAD_CASE_NOTE", "SESSION_NOTE"})
MEMORY_STATUSES = frozenset({"PROPOSED", "ACTIVE", "ARCHIVED"})


def _not_found() -> AppError:
    return AppError(ErrorCode.NOT_FOUND, "memory not found", stage="memory")


class MemoryService:
    """All queries include store_id to prevent cross-store access by construction."""

    def __init__(self, session: Session) -> None:
        self.session = session

    @staticmethod
    def _validate_confidence(confidence: float) -> Decimal:
        if confidence < 0 or confidence > 1:
            raise AppError(ErrorCode.VALIDATION_ERROR, "confidence must be between 0 and 1", stage="memory")
        return Decimal(str(round(float(confidence), 4)))

    def create(
        self,
        *,
        store_id: str,
        memory_type: str,
        content: str,
        source_type: str,
        source_id: str,
        confidence: float,
        created_by: str,
        status: str = "PROPOSED",
        expires_at: datetime | None = None,
    ) -> AgentMemory:
        if memory_type not in MEMORY_TYPES:
            raise AppError(ErrorCode.VALIDATION_ERROR, "invalid memory_type", stage="memory")
        if status not in MEMORY_STATUSES:
            raise AppError(ErrorCode.VALIDATION_ERROR, "invalid memory status", stage="memory")
        if not content or not content.strip():
            raise AppError(ErrorCode.VALIDATION_ERROR, "memory content must not be empty", stage="memory")
        if not source_type or not source_id:
            raise AppError(ErrorCode.VALIDATION_ERROR, "memory source_type/source_id required", stage="memory")
        now = utc_now()
        row = AgentMemory(
            id=new_uuid7_str(),
            store_id=store_id,
            memory_type=memory_type,
            content=content.strip(),
            source_type=source_type,
            source_id=source_id,
            confidence=self._validate_confidence(confidence),
            status=status,
            expires_at=expires_at,
            created_by=created_by,
            updated_by=None,
            version=0,
            deleted_at=None,
            created_at=now,
            updated_at=now,
        )
        self.session.add(row)
        self.session.flush()
        return row

    def get(self, *, store_id: str, memory_id: str, include_deleted: bool = False) -> AgentMemory | None:
        conditions = [AgentMemory.id == memory_id, AgentMemory.store_id == store_id]
        if not include_deleted:
            conditions.append(AgentMemory.deleted_at.is_(None))
        return self.session.execute(select(AgentMemory).where(*conditions)).scalar_one_or_none()

    def get_any(self, *, memory_id: str, include_deleted: bool = False) -> AgentMemory | None:
        conditions = [AgentMemory.id == memory_id]
        if not include_deleted:
            conditions.append(AgentMemory.deleted_at.is_(None))
        return self.session.execute(select(AgentMemory).where(*conditions)).scalar_one_or_none()

    def list(
        self,
        *,
        store_id: str,
        memory_type: str | None = None,
        status: str | None = None,
        include_deleted: bool = False,
    ) -> list[AgentMemory]:
        conditions = [AgentMemory.store_id == store_id]
        if not include_deleted:
            conditions.append(AgentMemory.deleted_at.is_(None))
        if memory_type:
            conditions.append(AgentMemory.memory_type == memory_type)
        if status:
            conditions.append(AgentMemory.status == status)
        return list(
            self.session.execute(
                select(AgentMemory).where(*conditions).order_by(AgentMemory.created_at.desc())
            ).scalars().all()
        )

    def list_paged(
        self,
        *,
        store_id: str,
        memory_type: str | None = None,
        status: str | None = None,
        page: int = 1,
        page_size: int = 20,
        include_deleted: bool = False,
    ) -> tuple[list[AgentMemory], int]:
        conditions = [AgentMemory.store_id == store_id]
        if not include_deleted:
            conditions.append(AgentMemory.deleted_at.is_(None))
        if memory_type:
            conditions.append(AgentMemory.memory_type == memory_type)
        if status:
            conditions.append(AgentMemory.status == status)
        total = int(
            self.session.execute(select(func.count()).select_from(AgentMemory).where(*conditions)).scalar_one()
        )
        rows = (
            self.session.execute(
                select(AgentMemory)
                .where(*conditions)
                .order_by(AgentMemory.created_at.desc(), AgentMemory.id.desc())
                .offset((page - 1) * page_size)
                .limit(page_size)
            )
            .scalars()
            .all()
        )
        return list(rows), total

    def list_active(self, *, store_id: str, limit: int = 10) -> list[AgentMemory]:
        now = utc_now()
        rows = self.session.execute(
            select(AgentMemory)
            .where(
                AgentMemory.store_id == store_id,
                AgentMemory.status == "ACTIVE",
                AgentMemory.deleted_at.is_(None),
                (AgentMemory.expires_at.is_(None)) | (AgentMemory.expires_at > now),
            )
            .order_by(AgentMemory.updated_at.desc())
            .limit(max(1, min(limit, 50)))
        ).scalars().all()
        return list(rows)

    def update(
        self,
        *,
        store_id: str,
        memory_id: str,
        expected_version: int,
        updated_by: str,
        content: str | None = None,
        status: str | None = None,
        confidence: float | None = None,
        expires_at: datetime | None = None,
        update_expires_at: bool = False,
    ) -> AgentMemory:
        row = self.get(store_id=store_id, memory_id=memory_id)
        if row is None:
            raise _not_found()
        if row.version != expected_version:
            raise AppError(ErrorCode.VERSION_CONFLICT, "memory version conflict", stage="memory")
        values: dict[str, object] = {
            "updated_by": updated_by,
            "updated_at": utc_now(),
            "version": expected_version + 1,
        }
        if content is not None:
            if not content.strip():
                raise AppError(ErrorCode.VALIDATION_ERROR, "memory content must not be empty", stage="memory")
            values["content"] = content.strip()
        if status is not None:
            if status not in MEMORY_STATUSES:
                raise AppError(ErrorCode.VALIDATION_ERROR, "invalid memory status", stage="memory")
            values["status"] = status
        if confidence is not None:
            values["confidence"] = self._validate_confidence(confidence)
        if update_expires_at:
            values["expires_at"] = expires_at
        result = self.session.execute(
            update(AgentMemory)
            .where(
                AgentMemory.id == memory_id,
                AgentMemory.store_id == store_id,
                AgentMemory.version == expected_version,
                AgentMemory.deleted_at.is_(None),
            )
            .values(**values)
        )
        if result.rowcount != 1:
            raise AppError(ErrorCode.VERSION_CONFLICT, "memory version conflict", stage="memory")
        self.session.flush()
        refreshed = self.get(store_id=store_id, memory_id=memory_id)
        if refreshed is None:
            raise _not_found()
        return refreshed

    def soft_delete(
        self,
        *,
        store_id: str,
        memory_id: str,
        deleted_by: str,
        expected_version: int | None = None,
    ) -> AgentMemory:
        row = self.get(store_id=store_id, memory_id=memory_id)
        if row is None:
            raise _not_found()
        version = row.version if expected_version is None else expected_version
        if row.version != version:
            raise AppError(ErrorCode.VERSION_CONFLICT, "memory version conflict", stage="memory")
        now = utc_now()
        result = self.session.execute(
            update(AgentMemory)
            .where(
                AgentMemory.id == memory_id,
                AgentMemory.store_id == store_id,
                AgentMemory.version == version,
                AgentMemory.deleted_at.is_(None),
            )
            .values(
                deleted_at=now,
                status="ARCHIVED",
                updated_by=deleted_by,
                updated_at=now,
                version=version + 1,
            )
        )
        if result.rowcount != 1:
            raise AppError(ErrorCode.VERSION_CONFLICT, "memory version conflict", stage="memory")
        self.session.flush()
        refreshed = self.get(store_id=store_id, memory_id=memory_id, include_deleted=True)
        if refreshed is None:
            raise _not_found()
        return refreshed
