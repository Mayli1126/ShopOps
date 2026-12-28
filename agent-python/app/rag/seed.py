"""Idempotent T19 policy/SOP seed importer for the Agent knowledge base."""
from __future__ import annotations

import json
import logging
import os
import uuid
from pathlib import Path
from typing import Any

from sqlalchemy import select

from app.models.entities import KnowledgeDocument
from app.observability.logging import log_event
from app.rag.knowledge_service import (
    DOC_TYPES,
    GLOBAL_SCOPE,
    SYSTEM_SEED_ACTOR_ID,
    KnowledgeService,
    _checksum,
)
from app.runtime.time_utils import parse_iso_datetime, utc_now

logger = logging.getLogger("shopops.knowledge.seed")

ENV_SEED_FILE = "KNOWLEDGE_SEED_FILE"
_REPO_RELATIVE_SEED = Path("backend-java/src/main/resources/seed/knowledge/policy-sop-seed.json")


def resolve_seed_path(seed_path: str | Path | None = None) -> Path:
    candidates: list[Path] = []
    if seed_path:
        candidates.append(Path(seed_path))
    env_path = os.environ.get(ENV_SEED_FILE)
    if env_path:
        candidates.append(Path(env_path))
    # app/rag/seed.py -> agent-python/app/rag -> parents[3] is repository root
    repo_root = Path(__file__).resolve().parents[3]
    candidates.append(repo_root / _REPO_RELATIVE_SEED)
    candidates.append(Path.cwd() / _REPO_RELATIVE_SEED)
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    raise FileNotFoundError(
        f"knowledge seed file not found; pass --seed-file or set {ENV_SEED_FILE}"
    )


def _load_seed_payload(path: Path) -> dict[str, Any]:
    try:
        payload = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise ValueError("knowledge seed file is not valid JSON") from exc
    if not isinstance(payload, dict) or not isinstance(payload.get("documents"), list):
        raise ValueError("knowledge seed file must contain documents[]")
    documents = payload["documents"]
    if not documents:
        raise ValueError("knowledge seed file has no documents")
    seen_ids: set[str] = set()
    for item in documents:
        if not isinstance(item, dict):
            raise ValueError("seed document must be an object")
        doc_id = str(item.get("id") or "")
        try:
            parsed_id = str(uuid.UUID(doc_id))
        except (ValueError, TypeError) as exc:
            raise ValueError("seed document id must be a UUID") from exc
        if parsed_id in seen_ids:
            raise ValueError("duplicate seed document id")
        seen_ids.add(parsed_id)
        if item.get("doc_type") not in DOC_TYPES:
            raise ValueError("seed document doc_type invalid")
        if not str(item.get("title") or "").strip():
            raise ValueError("seed document title missing")
        if not str(item.get("version") or "").strip():
            raise ValueError("seed document version missing")
        content = item.get("content")
        if not isinstance(content, str) or not content.strip():
            raise ValueError("seed document content missing")
        expected = item.get("checksum")
        if expected and str(expected) != _checksum(content):
            raise ValueError("seed document checksum mismatch")
    return payload


async def import_seed_documents(
    service: KnowledgeService,
    seed_path: str | Path | None = None,
    *,
    actor_id: str = SYSTEM_SEED_ACTOR_ID,
) -> dict[str, Any]:
    path = resolve_seed_path(seed_path)
    payload = _load_seed_payload(path)
    documents = payload["documents"]
    summary: dict[str, Any] = {
        "seed_file": str(path),
        "seed_version": payload.get("seed_version"),
        "total": len(documents),
        "inserted": 0,
        "updated": 0,
        "skipped": 0,
        "reindexed": 0,
        "failed": 0,
    }
    for item in documents:
        doc_id = str(uuid.UUID(str(item["id"])))
        doc_type = str(item["doc_type"])
        title = str(item["title"]).strip()
        version = str(item["version"]).strip()
        content = str(item["content"])
        digest = _checksum(content)
        raw_store_id = item.get("store_id")
        store_id = str(raw_store_id) if raw_store_id is not None else None
        scope_key = str(item.get("scope_key") or (GLOBAL_SCOPE if store_id is None else store_id))
        effective_from = (
            parse_iso_datetime(item["effective_from"]) if item.get("effective_from") else None
        )
        effective_to = parse_iso_datetime(item["effective_to"]) if item.get("effective_to") else None
        source = item.get("source")
        try:
            target_id = doc_id
            state: dict[str, Any] = {"mode": "new"}
            with service.session_factory() as session:
                existing = session.get(KnowledgeDocument, doc_id)
                if existing is None:
                    existing = session.execute(
                        select(KnowledgeDocument)
                        .where(
                            KnowledgeDocument.scope_key == scope_key,
                            KnowledgeDocument.doc_type == doc_type,
                            KnowledgeDocument.title == title,
                            KnowledgeDocument.version == version,
                        )
                        .limit(1)
                    ).scalar_one_or_none()
                if existing is None:
                    now = utc_now()
                    doc = KnowledgeDocument(
                        id=doc_id,
                        store_id=store_id,
                        scope_key=scope_key,
                        doc_type=doc_type,
                        title=title,
                        version=version,
                        status="DRAFT",
                        effective_from=effective_from,
                        effective_to=effective_to,
                        source=source,
                        checksum=digest,
                        content=content,
                        created_by=actor_id,
                        created_at=now,
                        updated_at=now,
                    )
                    session.add(doc)
                    session.commit()
                    state = {"mode": "publish_new"}
                else:
                    target_id = existing.id
                    state = {
                        "mode": "existing",
                        "status": existing.status,
                        "checksum": existing.checksum,
                    }
            if state["mode"] == "publish_new":
                operation = await service.publish_document(target_id, actor_id=actor_id)
                if (operation.get("job") or {}).get("status") == "SUCCEEDED":
                    summary["inserted"] += 1
                else:
                    summary["failed"] += 1
                continue

            chunks, _ = await service.list_chunks(target_id)
            indexed_chunks = [chunk for chunk in chunks if chunk.get("vector_status") == "INDEXED"]
            if (
                state["status"] == "PUBLISHED"
                and state["checksum"] == digest
                and indexed_chunks
            ):
                summary["skipped"] += 1
                continue
            if state["status"] == "PUBLISHED" and state["checksum"] == digest:
                operation = await service.reindex_document(target_id, actor_id=actor_id)
                if (operation.get("job") or {}).get("status") == "SUCCEEDED":
                    summary["reindexed"] += 1
                else:
                    summary["failed"] += 1
                continue
            with service.session_factory() as session:
                existing = session.execute(
                    select(KnowledgeDocument)
                    .where(KnowledgeDocument.id == target_id)
                    .with_for_update()
                ).scalar_one()
                existing.doc_type = doc_type
                existing.title = title
                existing.version = version
                existing.content = content
                existing.checksum = digest
                existing.effective_from = effective_from
                existing.effective_to = effective_to
                existing.source = source
                existing.status = "DRAFT"
                existing.updated_at = utc_now()
                session.commit()
            operation = await service.publish_document(target_id, actor_id=actor_id)
            if (operation.get("job") or {}).get("status") == "SUCCEEDED":
                summary["updated"] += 1
            else:
                summary["failed"] += 1
        except Exception as exc:
            summary["failed"] += 1
            log_event(
                logger,
                logging.WARNING,
                "knowledge.seed_document_failed",
                "seed document import failed",
                document_id=doc_id,
                error_type=type(exc).__name__,
            )
    log_event(
        logger,
        logging.INFO,
        "knowledge.seed_import",
        "knowledge seed import finished",
        total=summary["total"],
        inserted=summary["inserted"],
        updated=summary["updated"],
        skipped=summary["skipped"],
        reindexed=summary["reindexed"],
        failed=summary["failed"],
    )
    return summary


__all__ = ["ENV_SEED_FILE", "import_seed_documents", "resolve_seed_path"]
