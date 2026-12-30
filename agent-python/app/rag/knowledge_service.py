"""Knowledge document lifecycle, ingestion/indexing and hybrid RAG search (T23)."""
from __future__ import annotations

import asyncio
import copy
import hashlib
import json
import logging
import re
import threading
import uuid
from dataclasses import dataclass
from datetime import datetime
from typing import Any, Sequence

from sqlalchemy import delete, func, or_, select, update
from sqlalchemy.orm import Session, sessionmaker

from app.core.errors import AppError, ErrorCode
from app.core.ids import new_uuid7_str
from app.models.entities import KnowledgeChunk, KnowledgeDocument, KnowledgeIngestJob
from app.observability.logging import log_event
from app.observability.redaction import redact_text
from app.rag.bm25 import BM25Index
from app.rag.chunking import chunk_text
from app.rag.embeddings import Embedder, RagDependencyError, create_embedder
from app.rag.fusion import rrf_fuse
from app.rag.idempotency import (
    IdempotencyStore,
    build_idempotency_key,
    create_idempotency_store,
)
from app.rag.query_rewrite import normalize_query, rewrite_query
from app.rag.reranker import Reranker, create_reranker
from app.rag.vector_store import (
    KnowledgeVectorStore,
    VectorPoint,
    create_vector_store,
)
from app.runtime.time_utils import isoformat_utc, to_db_utc, utc_now

logger = logging.getLogger("shopops.knowledge")

DOC_TYPES = frozenset({"POLICY", "SOP", "COMPLIANCE_RULE", "MARKETING_RULE"})
DOC_STATUSES = frozenset({"DRAFT", "PUBLISHED", "ARCHIVED"})
GLOBAL_SCOPE = "GLOBAL"
SYSTEM_SEED_ACTOR_ID = "00000000-0000-7000-8000-000000000001"
_CHUNK_NAMESPACE = uuid.UUID("6f6c9a8e-2f1e-5c3a-9b4d-0d2f8b7a1c44")
_COLLECTION_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")


def hash_knowledge_request(payload: Any) -> str:
    canonical = json.dumps(payload, ensure_ascii=False, sort_keys=True, separators=(",", ":"), default=str)
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def _checksum(content: str) -> str:
    return hashlib.sha256(content.encode("utf-8")).hexdigest()


def _not_found() -> AppError:
    return AppError(ErrorCode.NOT_FOUND, "knowledge document not found", stage="knowledge")


def _state_conflict(message: str) -> AppError:
    return AppError(ErrorCode.STATE_CONFLICT, message, stage="knowledge")


def _validation_error(message: str) -> AppError:
    return AppError(ErrorCode.VALIDATION_ERROR, message, stage="knowledge")


def _validate_times(effective_from: datetime | None, effective_to: datetime | None) -> None:
    if effective_from is not None and effective_to is not None and effective_from > effective_to:
        raise _validation_error("effective_from must not be later than effective_to")


def _doc_to_dict(doc: KnowledgeDocument) -> dict[str, Any]:
    return {
        "document_id": doc.id,
        "store_id": doc.store_id,
        "scope_key": doc.scope_key,
        "doc_type": doc.doc_type,
        "title": doc.title,
        "version": doc.version,
        "status": doc.status,
        "effective_from": isoformat_utc(doc.effective_from),
        "effective_to": isoformat_utc(doc.effective_to),
        "source": doc.source,
        "checksum": doc.checksum,
        "content": doc.content,
        "created_by": doc.created_by,
        "created_at": isoformat_utc(doc.created_at),
        "updated_at": isoformat_utc(doc.updated_at),
    }


def _chunk_to_dict(chunk: KnowledgeChunk) -> dict[str, Any]:
    return {
        "chunk_id": chunk.id,
        "document_id": chunk.document_id,
        "chunk_no": chunk.chunk_no,
        "content": chunk.content,
        "token_count": chunk.token_count,
        "embedding_id": chunk.embedding_id,
        "vector_status": chunk.vector_status,
    }


def _job_to_dict(job: KnowledgeIngestJob) -> dict[str, Any]:
    return {
        "ingest_job_id": job.id,
        "document_id": job.document_id,
        "action": job.action,
        "status": job.status,
        "error_message": job.error_message,
        "started_at": isoformat_utc(job.started_at),
        "finished_at": isoformat_utc(job.finished_at),
    }


@dataclass(frozen=True)
class _EligibleChunk:
    chunk_id: str
    document_id: str
    chunk_no: int
    content: str
    token_count: int
    embedding_id: str | None
    vector_status: str
    title: str
    doc_type: str
    version: str
    source: str | None
    scope_key: str
    store_id: str | None
    updated_at: datetime | None


class KnowledgeService:
    """Agent-domain knowledge service; owns only shopops_agent and vector index."""

    def __init__(
        self,
        *,
        settings: Any,
        session_factory: sessionmaker[Session],
        embedder: Embedder | None = None,
        reranker: Reranker | None = None,
        vector_store: KnowledgeVectorStore | None = None,
        idempotency_store: IdempotencyStore | None = None,
    ) -> None:
        self.settings = settings
        self.session_factory = session_factory
        self.embedder: Embedder = embedder or create_embedder(settings)
        self.reranker: Reranker = reranker or create_reranker(settings)
        self.vector_store: KnowledgeVectorStore = vector_store or create_vector_store(settings)
        self._idempotency_store: IdempotencyStore = idempotency_store or create_idempotency_store(settings)
        self._bm25_cache: dict[tuple[str, str], tuple[Any, BM25Index]] = {}
        self._cache_lock = threading.Lock()
        self._collection_name: str | None = None

    # ------------------------------------------------------------- idempotency
    async def _idempotent(
        self,
        *,
        endpoint: str,
        actor_id: str,
        idempotency_key: str | None,
        request_hash: str,
        operation: Any,
    ) -> dict[str, Any]:
        if not idempotency_key:
            return await operation()
        store_key = build_idempotency_key(endpoint, actor_id, idempotency_key)
        claim = await asyncio.to_thread(self._idempotency_store.claim, store_key, request_hash)
        if not claim.acquired:
            return copy.deepcopy(claim.replayed_result or {})
        try:
            result = await operation()
        except Exception:
            await asyncio.to_thread(self._idempotency_store.release, store_key)
            raise
        await asyncio.to_thread(self._idempotency_store.complete, store_key, request_hash, result)
        return result

    # ----------------------------------------------------------------- audit
    def _audit(
        self,
        action: str,
        *,
        document_id: str,
        store_id: str | None,
        actor_id: str,
        status: str,
        extra: dict[str, Any] | None = None,
    ) -> None:
        fields: dict[str, Any] = {
            "action": action,
            "document_id": document_id,
            "store_id": store_id or GLOBAL_SCOPE,
            "actor_id": actor_id,
            "status": status,
        }
        if extra:
            fields.update(extra)
        log_event(
            logger,
            logging.INFO,
            "knowledge.audit",
            "knowledge document operation",
            **fields,
        )

    # ------------------------------------------------------------- collection
    def _collection_name_for(self, model_name: str, dimension: int) -> str:
        if self._collection_name:
            return self._collection_name
        override = getattr(self.settings, "rag_collection_name", None)
        if override:
            name = str(override).strip()
        else:
            slug = re.sub(r"[^a-z0-9]+", "_", str(model_name).lower()).strip("_") or "model"
            name = f"knowledge_{slug}_{int(dimension)}"
            if len(name) > 64:
                digest = hashlib.sha256(f"{model_name}:{dimension}".encode("utf-8")).hexdigest()[:16]
                name = f"knowledge_{digest}_{int(dimension)}"
        if not _COLLECTION_NAME_RE.fullmatch(name):
            raise ValueError("invalid knowledge collection name")
        self._collection_name = name
        return name

    async def _resolve_collection_name(self) -> str:
        if self._collection_name:
            return self._collection_name
        return self._collection_name_for(self.embedder.model_name, int(self.embedder.dimension))

    # ------------------------------------------------------------- documents
    async def create_document(
        self,
        *,
        store_id: str | None,
        doc_type: str,
        title: str,
        version: str,
        content: str,
        effective_from: datetime | None = None,
        effective_to: datetime | None = None,
        source: str | None = None,
        actor_id: str,
        idempotency_key: str | None = None,
        request_hash: str | None = None,
    ) -> dict[str, Any]:
        async def operation() -> dict[str, Any]:
            if doc_type not in DOC_TYPES:
                raise _validation_error("invalid doc_type")
            title_value = (title or "").strip()
            version_value = (version or "").strip()
            if not title_value or not version_value or not (content or "").strip():
                raise _validation_error("title, version and content are required")
            if len(title_value) > 255 or len(version_value) > 64:
                raise _validation_error("title or version is too long")
            from_db = to_db_utc(effective_from) if effective_from is not None else None
            to_db = to_db_utc(effective_to) if effective_to is not None else None
            _validate_times(from_db, to_db)
            scope_key = GLOBAL_SCOPE if store_id is None else str(store_id)
            now = utc_now()
            digest = _checksum(content)
            with self.session_factory() as session:
                duplicate = session.execute(
                    select(KnowledgeDocument.id)
                    .where(
                        KnowledgeDocument.scope_key == scope_key,
                        KnowledgeDocument.doc_type == doc_type,
                        KnowledgeDocument.title == title_value,
                        KnowledgeDocument.version == version_value,
                    )
                    .limit(1)
                ).scalar_one_or_none()
                if duplicate is not None:
                    raise _state_conflict("document with same scope/doc_type/title/version already exists")
                doc = KnowledgeDocument(
                    id=new_uuid7_str(),
                    store_id=store_id,
                    scope_key=scope_key,
                    doc_type=doc_type,
                    title=title_value,
                    version=version_value,
                    status="DRAFT",
                    effective_from=from_db,
                    effective_to=to_db,
                    source=source,
                    checksum=digest,
                    content=content,
                    created_by=actor_id,
                    created_at=now,
                    updated_at=now,
                )
                session.add(doc)
                session.commit()
                data = _doc_to_dict(doc)
            self._audit(
                "CREATE",
                document_id=data["document_id"],
                store_id=store_id,
                actor_id=actor_id,
                status="DRAFT",
                extra={"checksum": digest},
            )
            return data

        payload = {
            "store_id": store_id,
            "doc_type": doc_type,
            "title": title,
            "version": version,
            "content": content,
            "effective_from": isoformat_utc(effective_from) if effective_from else None,
            "effective_to": isoformat_utc(effective_to) if effective_to else None,
            "source": source,
        }
        return await self._idempotent(
            endpoint="POST /api/agent/knowledge/documents",
            actor_id=actor_id,
            idempotency_key=idempotency_key,
            request_hash=request_hash or hash_knowledge_request(payload),
            operation=operation,
        )

    async def get_document(self, document_id: str) -> dict[str, Any] | None:
        with self.session_factory() as session:
            doc = session.get(KnowledgeDocument, document_id)
            return _doc_to_dict(doc) if doc is not None else None

    async def list_documents(
        self,
        *,
        store_id: str | None = None,
        global_scope: bool = False,
        doc_type: str | None = None,
        status: str | None = None,
        page: int = 1,
        page_size: int = 20,
    ) -> tuple[list[dict[str, Any]], int]:
        if doc_type is not None and doc_type not in DOC_TYPES:
            raise _validation_error("invalid doc_type")
        if status is not None and status not in DOC_STATUSES:
            raise _validation_error("invalid status")
        conditions = []
        if global_scope:
            conditions.append(KnowledgeDocument.scope_key == GLOBAL_SCOPE)
        elif store_id:
            conditions.append(KnowledgeDocument.scope_key == str(store_id))
        else:
            raise _validation_error("store scope is required")
        if doc_type:
            conditions.append(KnowledgeDocument.doc_type == doc_type)
        if status:
            conditions.append(KnowledgeDocument.status == status)
        with self.session_factory() as session:
            total = session.execute(
                select(func.count()).select_from(KnowledgeDocument).where(*conditions)
            ).scalar_one()
            rows = session.execute(
                select(KnowledgeDocument)
                .where(*conditions)
                .order_by(KnowledgeDocument.created_at.desc(), KnowledgeDocument.id.desc())
                .offset((page - 1) * page_size)
                .limit(page_size)
            ).scalars().all()
            return [_doc_to_dict(row) for row in rows], int(total)

    def _next_version(
        self,
        session: Session,
        *,
        scope_key: str,
        doc_type: str,
        title: str,
        base_version: str,
    ) -> str:
        match = re.match(r"^(.*?)(\d+)$", base_version)
        if match:
            prefix, number_text = match.groups()
            width = len(number_text)
            candidate_number = int(number_text) + 1
            while True:
                candidate = f"{prefix}{str(candidate_number).zfill(width)}"
                exists = session.execute(
                    select(KnowledgeDocument.id)
                    .where(
                        KnowledgeDocument.scope_key == scope_key,
                        KnowledgeDocument.doc_type == doc_type,
                        KnowledgeDocument.title == title,
                        KnowledgeDocument.version == candidate,
                    )
                    .limit(1)
                ).scalar_one_or_none()
                if exists is None:
                    return candidate
                candidate_number += 1
        suffix = 2
        while True:
            candidate = f"{base_version}-{suffix}"
            exists = session.execute(
                select(KnowledgeDocument.id)
                .where(
                    KnowledgeDocument.scope_key == scope_key,
                    KnowledgeDocument.doc_type == doc_type,
                    KnowledgeDocument.title == title,
                    KnowledgeDocument.version == candidate,
                )
                .limit(1)
            ).scalar_one_or_none()
            if exists is None:
                return candidate
            suffix += 1

    async def update_document(
        self,
        document_id: str,
        *,
        updates: dict[str, Any],
        actor_id: str,
        idempotency_key: str | None = None,
        request_hash: str | None = None,
    ) -> dict[str, Any]:
        async def operation() -> dict[str, Any]:
            allowed = {"title", "doc_type", "content", "effective_from", "effective_to", "source"}
            unknown = set(updates) - allowed
            if unknown:
                raise _validation_error("unsupported document fields")
            with self.session_factory() as session:
                doc = session.execute(
                    select(KnowledgeDocument)
                    .where(KnowledgeDocument.id == document_id)
                    .with_for_update()
                ).scalar_one_or_none()
                if doc is None:
                    raise _not_found()
                if doc.status == "ARCHIVED":
                    raise _state_conflict("archived document cannot be edited")
                now = utc_now()
                applied: dict[str, Any] = {}
                if "title" in updates:
                    if updates["title"] is None or not str(updates["title"]).strip():
                        raise _validation_error("title must not be blank")
                    applied["title"] = str(updates["title"]).strip()
                if "doc_type" in updates:
                    if updates["doc_type"] not in DOC_TYPES:
                        raise _validation_error("invalid doc_type")
                    applied["doc_type"] = updates["doc_type"]
                if "content" in updates:
                    if updates["content"] is None or not str(updates["content"]).strip():
                        raise _validation_error("content must not be blank")
                    applied["content"] = str(updates["content"])
                if "effective_from" in updates:
                    value = updates["effective_from"]
                    applied["effective_from"] = to_db_utc(value) if value is not None else None
                if "effective_to" in updates:
                    value = updates["effective_to"]
                    applied["effective_to"] = to_db_utc(value) if value is not None else None
                if "source" in updates:
                    applied["source"] = updates["source"]
                new_from = applied.get("effective_from", doc.effective_from)
                new_to = applied.get("effective_to", doc.effective_to)
                _validate_times(new_from, new_to)

                if doc.status == "DRAFT":
                    new_title = applied.get("title", doc.title)
                    new_doc_type = applied.get("doc_type", doc.doc_type)
                    duplicate = session.execute(
                        select(KnowledgeDocument.id)
                        .where(
                            KnowledgeDocument.scope_key == doc.scope_key,
                            KnowledgeDocument.doc_type == new_doc_type,
                            KnowledgeDocument.title == new_title,
                            KnowledgeDocument.version == doc.version,
                            KnowledgeDocument.id != doc.id,
                        )
                        .limit(1)
                    ).scalar_one_or_none()
                    if duplicate is not None:
                        raise _state_conflict("document with same scope/doc_type/title/version already exists")
                    doc.title = new_title
                    doc.doc_type = new_doc_type
                    if "content" in applied:
                        doc.content = applied["content"]
                        doc.checksum = _checksum(doc.content)
                    doc.effective_from = new_from
                    doc.effective_to = new_to
                    if "source" in applied:
                        doc.source = applied["source"]
                    doc.updated_at = now
                    session.commit()
                    data = _doc_to_dict(doc)
                    self._audit(
                        "UPDATE",
                        document_id=data["document_id"],
                        store_id=data["store_id"],
                        actor_id=actor_id,
                        status=data["status"],
                        extra={"checksum": data["checksum"]},
                    )
                    return data

                if doc.status != "PUBLISHED":
                    raise _state_conflict("document status does not allow editing")
                # PUBLISHED: never mutate in place; create a new DRAFT version.
                new_title = applied.get("title", doc.title)
                new_doc_type = applied.get("doc_type", doc.doc_type)
                new_version = self._next_version(
                    session,
                    scope_key=doc.scope_key,
                    doc_type=new_doc_type,
                    title=new_title,
                    base_version=doc.version,
                )
                new_content = applied.get("content", doc.content)
                new_doc = KnowledgeDocument(
                    id=new_uuid7_str(),
                    store_id=doc.store_id,
                    scope_key=doc.scope_key,
                    doc_type=new_doc_type,
                    title=new_title,
                    version=new_version,
                    status="DRAFT",
                    effective_from=new_from,
                    effective_to=new_to,
                    source=applied.get("source", doc.source),
                    checksum=_checksum(new_content),
                    content=new_content,
                    created_by=actor_id,
                    created_at=now,
                    updated_at=now,
                )
                session.add(new_doc)
                session.commit()
                data = _doc_to_dict(new_doc)
                self._audit(
                    "UPDATE_NEW_VERSION",
                    document_id=data["document_id"],
                    store_id=data["store_id"],
                    actor_id=actor_id,
                    status="DRAFT",
                    extra={"previous_document_id": doc.id, "checksum": data["checksum"]},
                )
                return data

        request_payload = {"document_id": document_id, "updates": updates}
        return await self._idempotent(
            endpoint="PUT /api/agent/knowledge/documents/{id}",
            actor_id=actor_id,
            idempotency_key=idempotency_key,
            request_hash=request_hash or hash_knowledge_request(request_payload),
            operation=operation,
        )

    # ---------------------------------------------------------------- jobs
    def _create_job(self, session: Session, document_id: str, action: str) -> KnowledgeIngestJob:
        now = utc_now()
        job = KnowledgeIngestJob(
            id=new_uuid7_str(),
            document_id=document_id,
            action=action,
            status="PENDING",
            error_message=None,
            started_at=None,
            finished_at=None,
            created_at=now,
            updated_at=now,
        )
        session.add(job)
        session.flush()
        return job

    async def _process_archive_job(self, job_id: str) -> dict[str, Any] | None:
        with self.session_factory() as session:
            job = session.execute(
                select(KnowledgeIngestJob).where(KnowledgeIngestJob.id == job_id).with_for_update()
            ).scalar_one_or_none()
            if job is None:
                return None
            now = utc_now()
            job.status = "RUNNING"
            job.started_at = now
            job.updated_at = now
            document_id = job.document_id
            session.commit()
        try:
            collection = await self._resolve_collection_name()
            await self.vector_store.delete_document(collection, document_id)
            status = "SUCCEEDED"
            error = None
        except Exception as exc:
            status = "FAILED"
            error = redact_text(f"{type(exc).__name__}: {exc}")[:500]
            log_event(
                logger,
                logging.WARNING,
                "knowledge.archive_failed",
                "knowledge archive vector cleanup failed",
                document_id=document_id,
                error_type=type(exc).__name__,
            )
        with self.session_factory() as session:
            job = session.execute(
                select(KnowledgeIngestJob).where(KnowledgeIngestJob.id == job_id).with_for_update()
            ).scalar_one_or_none()
            if job is not None:
                now = utc_now()
                job.status = status
                job.error_message = error
                job.finished_at = now
                job.updated_at = now
                session.commit()
                data = _job_to_dict(job)
            else:
                data = None
        self._invalidate_cache()
        return data

    async def _process_ingest_job(self, job_id: str) -> dict[str, Any] | None:
        with self.session_factory() as session:
            job = session.execute(
                select(KnowledgeIngestJob).where(KnowledgeIngestJob.id == job_id).with_for_update()
            ).scalar_one_or_none()
            if job is None:
                return None
            doc = session.get(KnowledgeDocument, job.document_id)
            if doc is None:
                now = utc_now()
                job.status = "FAILED"
                job.error_message = "document not found"
                job.finished_at = now
                job.updated_at = now
                session.commit()
                return _job_to_dict(job)
            now = utc_now()
            job.status = "RUNNING"
            job.started_at = now
            job.finished_at = None
            job.error_message = None
            job.updated_at = now
            snapshot = {
                "id": doc.id,
                "content": doc.content,
                "version": doc.version,
                "checksum": doc.checksum,
                "title": doc.title,
                "doc_type": doc.doc_type,
                "source": doc.source,
                "scope_key": doc.scope_key,
                "store_id": doc.store_id,
                "effective_from": isoformat_utc(doc.effective_from),
                "effective_to": isoformat_utc(doc.effective_to),
            }
            session.commit()

        doc_id = snapshot["id"]
        chunk_ids: list[str] = []
        chunks_replaced = False
        collection: str | None = None
        try:
            drafts = chunk_text(
                snapshot["content"],
                int(self.settings.rag_chunk_tokens),
                int(self.settings.rag_chunk_overlap),
            )
            if not drafts:
                raise ValueError("document produced no chunks")
            vectors = await self.embedder.embed_texts([draft.text for draft in drafts])
            if len(vectors) != len(drafts):
                raise RuntimeError("embedding count mismatch")
            dimension = len(vectors[0]) if vectors else 0
            if dimension <= 0 or any(len(vector) != dimension for vector in vectors):
                raise RuntimeError("embedding dimension invalid")
            collection = self._collection_name_for(self.embedder.model_name, dimension)
            now = utc_now()
            for chunk_no in range(1, len(drafts) + 1):
                chunk_ids.append(
                    str(
                        uuid.uuid5(
                            _CHUNK_NAMESPACE,
                            f"{doc_id}:{snapshot['version']}:{snapshot['checksum']}:{chunk_no}",
                        )
                    )
                )
            # Step 1: persist PENDING chunks before touching the vector store.
            with self.session_factory() as session:
                session.execute(delete(KnowledgeChunk).where(KnowledgeChunk.document_id == doc_id))
                for chunk_no, (draft, chunk_id) in enumerate(zip(drafts, chunk_ids, strict=True), start=1):
                    session.add(
                        KnowledgeChunk(
                            id=chunk_id,
                            document_id=doc_id,
                            chunk_no=chunk_no,
                            content=draft.text,
                            token_count=draft.token_count,
                            embedding_id=chunk_id,
                            vector_status="PENDING",
                            created_at=now,
                            updated_at=now,
                        )
                    )
                session.commit()
            chunks_replaced = True

            # Step 2: write/refresh Qdrant vectors, then mark chunks INDEXED.
            await self.vector_store.ensure_collection(collection, dimension)
            await self.vector_store.delete_document(collection, doc_id)
            payload_base = {
                "document_id": doc_id,
                "store_id": snapshot["store_id"] or "",
                "scope_key": snapshot["scope_key"],
                "version": snapshot["version"],
                "status": "PUBLISHED",
                "doc_type": snapshot["doc_type"],
                "title": snapshot["title"],
                "source": snapshot["source"],
                "checksum": snapshot["checksum"],
                "effective_from": snapshot["effective_from"],
                "effective_to": snapshot["effective_to"],
            }
            points = []
            for chunk_no, (draft, vector, chunk_id) in enumerate(
                zip(drafts, vectors, chunk_ids, strict=True), start=1
            ):
                payload = dict(payload_base)
                payload["chunk_no"] = chunk_no
                points.append(VectorPoint(id=chunk_id, vector=list(vector), payload=payload))
            await self.vector_store.upsert(collection, points)
            with self.session_factory() as session:
                session.execute(
                    update(KnowledgeChunk)
                    .where(KnowledgeChunk.id.in_(chunk_ids))
                    .values(vector_status="INDEXED", updated_at=utc_now())
                )
                job = session.execute(
                    select(KnowledgeIngestJob).where(KnowledgeIngestJob.id == job_id).with_for_update()
                ).scalar_one_or_none()
                if job is not None:
                    job.status = "SUCCEEDED"
                    job.error_message = None
                    job.finished_at = utc_now()
                    job.updated_at = utc_now()
                session.commit()
        except Exception as exc:
            message = redact_text(f"{type(exc).__name__}: {exc}")[:500]
            try:
                with self.session_factory() as session:
                    if chunks_replaced and chunk_ids:
                        session.execute(
                            update(KnowledgeChunk)
                            .where(KnowledgeChunk.id.in_(chunk_ids))
                            .values(vector_status="FAILED", updated_at=utc_now())
                        )
                    job = session.execute(
                        select(KnowledgeIngestJob).where(KnowledgeIngestJob.id == job_id).with_for_update()
                    ).scalar_one_or_none()
                    if job is not None:
                        job.status = "FAILED"
                        job.error_message = message
                        job.finished_at = utc_now()
                        job.updated_at = utc_now()
                    session.commit()
            except Exception:
                logger.warning("knowledge job failure state could not be persisted")
            if collection is not None and chunks_replaced:
                try:
                    await self.vector_store.delete_document(collection, doc_id)
                except Exception:
                    pass
            log_event(
                logger,
                logging.WARNING,
                "knowledge.ingest_failed",
                "knowledge ingest job failed",
                document_id=doc_id,
                error_type=type(exc).__name__,
            )
        self._invalidate_cache()
        with self.session_factory() as session:
            job = session.get(KnowledgeIngestJob, job_id)
            return _job_to_dict(job) if job is not None else None

    # ---------------------------------------------------------- publish/archive
    async def publish_document(
        self,
        document_id: str,
        *,
        actor_id: str,
        idempotency_key: str | None = None,
        request_hash: str | None = None,
    ) -> dict[str, Any]:
        async def operation() -> dict[str, Any]:
            archive_job_ids: list[str] = []
            with self.session_factory() as session:
                doc = session.execute(
                    select(KnowledgeDocument)
                    .where(KnowledgeDocument.id == document_id)
                    .with_for_update()
                ).scalar_one_or_none()
                if doc is None:
                    raise _not_found()
                if doc.status != "DRAFT":
                    raise _state_conflict("only DRAFT documents can be published")
                now = utc_now()
                older = session.execute(
                    select(KnowledgeDocument)
                    .where(
                        KnowledgeDocument.scope_key == doc.scope_key,
                        KnowledgeDocument.doc_type == doc.doc_type,
                        KnowledgeDocument.title == doc.title,
                        KnowledgeDocument.status == "PUBLISHED",
                        KnowledgeDocument.id != doc.id,
                    )
                    .with_for_update()
                ).scalars().all()
                for old_doc in older:
                    old_doc.status = "ARCHIVED"
                    old_doc.updated_at = now
                    archive_job_ids.append(self._create_job(session, old_doc.id, "ARCHIVE").id)
                doc.status = "PUBLISHED"
                doc.updated_at = now
                job = self._create_job(session, doc.id, "INGEST")
                job_id = job.id
                store_id = doc.store_id
                checksum = doc.checksum
                session.commit()
            for archive_job_id in archive_job_ids:
                await self._process_archive_job(archive_job_id)
            job_data = await self._process_ingest_job(job_id)
            self._audit(
                "PUBLISH",
                document_id=document_id,
                store_id=store_id,
                actor_id=actor_id,
                status="PUBLISHED",
                extra={"checksum": checksum, "ingest_job_id": job_id},
            )
            return {
                "document_id": document_id,
                "status": "PUBLISHED",
                "ingest_job_id": job_id,
                "job": job_data,
            }

        return await self._idempotent(
            endpoint="POST /api/agent/knowledge/documents/{id}/publish",
            actor_id=actor_id,
            idempotency_key=idempotency_key,
            request_hash=request_hash or hash_knowledge_request({"document_id": document_id}),
            operation=operation,
        )

    async def archive_document(
        self,
        document_id: str,
        *,
        actor_id: str,
        idempotency_key: str | None = None,
        request_hash: str | None = None,
    ) -> dict[str, Any]:
        async def operation() -> dict[str, Any]:
            with self.session_factory() as session:
                doc = session.execute(
                    select(KnowledgeDocument)
                    .where(KnowledgeDocument.id == document_id)
                    .with_for_update()
                ).scalar_one_or_none()
                if doc is None:
                    raise _not_found()
                if doc.status not in {"DRAFT", "PUBLISHED"}:
                    raise _state_conflict("document is already archived")
                now = utc_now()
                doc.status = "ARCHIVED"
                doc.updated_at = now
                job = self._create_job(session, doc.id, "ARCHIVE")
                job_id = job.id
                store_id = doc.store_id
                session.commit()
            job_data = await self._process_archive_job(job_id)
            self._audit(
                "ARCHIVE",
                document_id=document_id,
                store_id=store_id,
                actor_id=actor_id,
                status="ARCHIVED",
                extra={"ingest_job_id": job_id},
            )
            return {
                "document_id": document_id,
                "status": "ARCHIVED",
                "ingest_job_id": job_id,
                "job": job_data,
            }

        return await self._idempotent(
            endpoint="POST /api/agent/knowledge/documents/{id}/archive",
            actor_id=actor_id,
            idempotency_key=idempotency_key,
            request_hash=request_hash or hash_knowledge_request({"document_id": document_id}),
            operation=operation,
        )

    async def reindex_document(
        self,
        document_id: str,
        *,
        actor_id: str,
        idempotency_key: str | None = None,
        request_hash: str | None = None,
    ) -> dict[str, Any]:
        async def operation() -> dict[str, Any]:
            with self.session_factory() as session:
                doc = session.execute(
                    select(KnowledgeDocument)
                    .where(KnowledgeDocument.id == document_id)
                    .with_for_update()
                ).scalar_one_or_none()
                if doc is None:
                    raise _not_found()
                if doc.status != "PUBLISHED":
                    raise _state_conflict("only PUBLISHED documents can be reindexed")
                job = self._create_job(session, doc.id, "REINDEX")
                job_id = job.id
                store_id = doc.store_id
                checksum = doc.checksum
                session.commit()
            job_data = await self._process_ingest_job(job_id)
            self._audit(
                "REINDEX",
                document_id=document_id,
                store_id=store_id,
                actor_id=actor_id,
                status="PUBLISHED",
                extra={"checksum": checksum, "ingest_job_id": job_id},
            )
            return {
                "document_id": document_id,
                "status": "PUBLISHED",
                "ingest_job_id": job_id,
                "job": job_data,
            }

        return await self._idempotent(
            endpoint="POST /api/agent/knowledge/documents/{id}/reindex",
            actor_id=actor_id,
            idempotency_key=idempotency_key,
            request_hash=request_hash or hash_knowledge_request({"document_id": document_id}),
            operation=operation,
        )

    async def list_chunks(self, document_id: str) -> tuple[list[dict[str, Any]], int]:
        with self.session_factory() as session:
            rows = session.execute(
                select(KnowledgeChunk)
                .where(KnowledgeChunk.document_id == document_id)
                .order_by(KnowledgeChunk.chunk_no.asc())
            ).scalars().all()
            return [_chunk_to_dict(row) for row in rows], len(rows)

    # ---------------------------------------------------------------- search
    def _invalidate_cache(self) -> None:
        with self._cache_lock:
            self._bm25_cache.clear()

    def _load_eligible_chunks(self, store_id: str | None, doc_type: str | None) -> list[_EligibleChunk]:
        now = utc_now()
        conditions = [
            KnowledgeDocument.status == "PUBLISHED",
            KnowledgeChunk.vector_status == "INDEXED",
            or_(KnowledgeDocument.effective_from.is_(None), KnowledgeDocument.effective_from <= now),
            or_(KnowledgeDocument.effective_to.is_(None), KnowledgeDocument.effective_to >= now),
        ]
        if store_id:
            conditions.append(KnowledgeDocument.scope_key.in_((GLOBAL_SCOPE, str(store_id))))
        else:
            conditions.append(KnowledgeDocument.scope_key == GLOBAL_SCOPE)
        if doc_type:
            conditions.append(KnowledgeDocument.doc_type == doc_type)
        with self.session_factory() as session:
            rows = session.execute(
                select(KnowledgeChunk, KnowledgeDocument)
                .join(KnowledgeDocument, KnowledgeChunk.document_id == KnowledgeDocument.id)
                .where(*conditions)
                .order_by(KnowledgeDocument.created_at.asc(), KnowledgeDocument.id.asc(), KnowledgeChunk.chunk_no.asc())
            ).all()
            return [
                _EligibleChunk(
                    chunk_id=chunk.id,
                    document_id=doc.id,
                    chunk_no=chunk.chunk_no,
                    content=chunk.content,
                    token_count=chunk.token_count,
                    embedding_id=chunk.embedding_id,
                    vector_status=chunk.vector_status,
                    title=doc.title,
                    doc_type=doc.doc_type,
                    version=doc.version,
                    source=doc.source,
                    scope_key=doc.scope_key,
                    store_id=doc.store_id,
                    updated_at=chunk.updated_at,
                )
                for chunk, doc in rows
            ]

    def _get_bm25_index(
        self,
        chunks: list[_EligibleChunk],
        store_id: str | None,
        doc_type: str | None,
    ) -> BM25Index:
        signature = tuple(
            (chunk.chunk_id, chunk.updated_at.isoformat() if chunk.updated_at else "") for chunk in chunks
        )
        cache_key = (str(store_id or GLOBAL_SCOPE), str(doc_type or "*"))
        with self._cache_lock:
            cached = self._bm25_cache.get(cache_key)
            if cached is not None and cached[0] == signature:
                return cached[1]
            index = BM25Index(chunks)
            self._bm25_cache[cache_key] = (signature, index)
            return index

    def _bm25_search_sync(
        self,
        chunks: list[_EligibleChunk],
        query: str,
        top_k: int,
        store_id: str | None,
        doc_type: str | None,
    ) -> list[tuple[str, float]]:
        index = self._get_bm25_index(chunks, store_id, doc_type)
        return index.search(query, top_k)

    async def _dense_search(
        self,
        query: str,
        *,
        store_id: str | None,
        doc_type: str | None,
        top_k: int,
    ) -> list[tuple[str, float]]:
        vectors = await self.embedder.embed_texts([query])
        if not vectors or not vectors[0]:
            return []
        vector = [float(value) for value in vectors[0]]
        dimension = len(vector)
        if dimension <= 0:
            return []
        collection = self._collection_name_for(self.embedder.model_name, dimension)
        try:
            hits = await self.vector_store.search(
                collection,
                vector,
                limit=top_k,
                store_id=store_id,
                doc_type=doc_type,
            )
        except Exception as exc:
            log_event(
                logger,
                logging.WARNING,
                "knowledge.vector_search_failed",
                "dense retrieval degraded to BM25 only",
                error_type=type(exc).__name__,
            )
            return []
        ranked: list[tuple[str, float]] = []
        seen: set[str] = set()
        for hit in sorted(hits, key=lambda item: (-float(item.score), item.id)):
            if hit.id in seen or float(hit.score) <= 0.0:
                continue
            seen.add(hit.id)
            ranked.append((hit.id, float(hit.score)))
            if len(ranked) >= top_k:
                break
        return ranked

    async def search(
        self,
        *,
        query: str,
        store_id: str | None = None,
        doc_type: str | None = None,
        top_k: int | None = None,
    ) -> list[dict[str, Any]]:
        original_query = normalize_query(query)
        if not original_query:
            raise _validation_error("query must not be empty")
        if doc_type is not None and doc_type not in DOC_TYPES:
            raise _validation_error("invalid doc_type")
        if top_k is not None and (int(top_k) < 1 or int(top_k) > 50):
            raise _validation_error("top_k must be between 1 and 50")
        final_top_n = int(top_k) if top_k is not None else int(self.settings.rag_rerank_top_n)
        candidate_k = max(int(self.settings.rag_top_k), final_top_n)
        rewritten = rewrite_query(
            original_query,
            enabled=bool(getattr(self.settings, "rag_query_rewrite_enabled", True)),
        )
        chunks = await asyncio.to_thread(self._load_eligible_chunks, store_id, doc_type)
        if not chunks:
            return []
        eligible = {chunk.chunk_id: chunk for chunk in chunks}
        bm25_task = asyncio.to_thread(
            self._bm25_search_sync, chunks, rewritten, candidate_k, store_id, doc_type
        )
        dense_task = self._dense_search(
            rewritten, store_id=store_id, doc_type=doc_type, top_k=candidate_k
        )
        try:
            bm25_ranked, dense_ranked = await asyncio.gather(bm25_task, dense_task)
        except RagDependencyError as exc:
            raise AppError(ErrorCode.INTERNAL_ERROR, str(exc), stage="rag") from exc
        bm25_ids: list[str] = []
        for chunk_id, _score in bm25_ranked:
            if chunk_id in eligible and chunk_id not in bm25_ids:
                bm25_ids.append(chunk_id)
        dense_ids: list[str] = []
        seen_dense: set[str] = set()
        for chunk_id, score in dense_ranked:
            if chunk_id in eligible and chunk_id not in seen_dense and score > 0.0:
                dense_ids.append(chunk_id)
                seen_dense.add(chunk_id)
                if len(dense_ids) >= candidate_k:
                    break
        if not bm25_ids and not dense_ids:
            return []
        fused = rrf_fuse([bm25_ids, dense_ids], k=int(self.settings.rag_rrf_k))
        fused_ids = [chunk_id for chunk_id, _score in fused if chunk_id in eligible]
        if not fused_ids:
            return []
        rrf_scores = {chunk_id: score for chunk_id, score in fused}
        candidate_chunks = [eligible[chunk_id] for chunk_id in fused_ids]
        try:
            reranked = await self.reranker.rerank(
                rewritten,
                [chunk.content for chunk in candidate_chunks],
                final_top_n,
            )
        except RagDependencyError as exc:
            raise AppError(ErrorCode.INTERNAL_ERROR, str(exc), stage="rag") from exc
        min_score = max(
            float(getattr(self.settings, "rag_min_rerank_score", 0.0) or 0.0),
            float(getattr(self.reranker, "relevance_floor", 0.0) or 0.0),
        )
        scored: list[tuple[float, float, str, _EligibleChunk]] = []
        seen_indexes: set[int] = set()
        for hit in reranked:
            index = int(hit.index)
            if index < 0 or index >= len(candidate_chunks) or index in seen_indexes:
                continue
            seen_indexes.add(index)
            score = float(hit.score)
            if score <= min_score:
                continue
            chunk = candidate_chunks[index]
            scored.append((score, rrf_scores.get(chunk.chunk_id, 0.0), chunk.chunk_id, chunk))
        scored.sort(key=lambda item: (-item[0], -item[1], item[2]))
        results: list[dict[str, Any]] = []
        for score, _rrf_score, _chunk_id, chunk in scored[:final_top_n]:
            results.append(
                {
                    "chunk_id": chunk.chunk_id,
                    "document_id": chunk.document_id,
                    "document_version": chunk.version,
                    "chunk_no": chunk.chunk_no,
                    "title": chunk.title,
                    "doc_type": chunk.doc_type,
                    "content": chunk.content,
                    "score": score,
                    "rerank_score": score,
                    "source": chunk.source,
                }
            )
        _annotate_cross_doc_conflicts(scored, results)
        return results

    async def close(self) -> None:
        try:
            self._idempotency_store.close()
        except Exception:
            pass
        try:
            await self.vector_store.close()
        except Exception:
            pass

    async def import_seed_documents(self, seed_path: str | None = None) -> dict[str, Any]:
        from app.rag.seed import import_seed_documents

        return await import_seed_documents(self, seed_path)


_CONFLICT_TOPIC_RE = re.compile(
    r"(无理由|退货|退款|换货|包邮|发票|赔付|改址|修改地址|取消订单|发货|优惠券|秒杀|保修)"
)
_NEGATIVE_RULE_RE = re.compile(r"(不支持|不允许|禁止|不可|不能|不予|拒绝|不退|不换|不提供)")
_POSITIVE_RULE_RE = re.compile(r"(?<!不)(?<!禁止)(支持|允许|可以|提供|予以|可退|可换)")
_DURATION_RE = re.compile(r"(\d+(?:\.\d+)?)\s*(工作日|小时|天|日)")


def _extract_rule_signature(text: str) -> tuple[set[str], int, set[tuple[str, str]]]:
    topics = set(_CONFLICT_TOPIC_RE.findall(text))
    has_neg = bool(_NEGATIVE_RULE_RE.search(text))
    has_pos = bool(_POSITIVE_RULE_RE.search(text))
    polarity = -1 if has_neg and not has_pos else (1 if has_pos and not has_neg else 0)
    durations = {(value, unit) for value, unit in _DURATION_RE.findall(text)}
    return topics, polarity, durations


def _annotate_cross_doc_conflicts(
    scored: list[tuple[float, float, str, _EligibleChunk]],
    results: list[dict[str, Any]],
) -> None:
    """Detect deterministic rule conflicts across distinct active documents (A2)."""
    if len(results) < 2:
        return
    chunks = [item[3] for item in scored[: len(results)]]
    signatures = [_extract_rule_signature(chunk.content) for chunk in chunks]
    for i in range(len(results)):
        ci = chunks[i]
        topics_i, pol_i, dur_i = signatures[i]
        if not topics_i:
            continue
        for j in range(i + 1, len(results)):
            cj = chunks[j]
            if ci.document_id == cj.document_id or ci.doc_type != cj.doc_type:
                continue
            topics_j, pol_j, dur_j = signatures[j]
            if not (topics_i & topics_j):
                continue
            polarity_conflict = pol_i != 0 and pol_j != 0 and pol_i != pol_j
            units_i = {unit: val for val, unit in dur_i}
            units_j = {unit: val for val, unit in dur_j}
            duration_conflict = any(
                units_i[unit] != units_j[unit] for unit in (set(units_i) & set(units_j))
            )
            if not (polarity_conflict or duration_conflict):
                continue
            if ci.scope_key != cj.scope_key:
                if ci.scope_key != GLOBAL_SCOPE and cj.scope_key == GLOBAL_SCOPE:
                    results[i]["scope_override"] = True
                    results[i]["overrides_document_id"] = cj.document_id
                elif cj.scope_key != GLOBAL_SCOPE and ci.scope_key == GLOBAL_SCOPE:
                    results[j]["scope_override"] = True
                    results[j]["overrides_document_id"] = ci.document_id
                continue
            for idx, other in ((i, cj), (j, ci)):
                results[idx]["conflict"] = True
                existing = results[idx].setdefault("conflict_with", [])
                if other.document_id not in existing:
                    existing.append(other.document_id)


__all__ = [
    "DOC_STATUSES",
    "DOC_TYPES",
    "GLOBAL_SCOPE",
    "KnowledgeService",
    "SYSTEM_SEED_ACTOR_ID",
    "hash_knowledge_request",
]
