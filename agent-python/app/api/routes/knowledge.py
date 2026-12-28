"""Knowledge management API (T23, specs/openapi/agent-python.json)."""
from __future__ import annotations

from uuid import UUID

from fastapi import APIRouter, Depends, Header, Path, Query, Request

from app.api.deps import get_current_user
from app.core.auth import AuthenticatedUser
from app.core.errors import AppError, ErrorCode
from app.rag.access import KnowledgeAccessService
from app.rag.knowledge_service import KnowledgeService
from app.schemas.envelope import success_response
from app.schemas.knowledge import (
    KnowledgeDocumentCreateRequest,
    KnowledgeDocumentStatus,
    KnowledgeDocType,
    KnowledgeDocumentUpdateRequest,
    KnowledgeSearchRequest,
)

router = APIRouter(prefix="/api/agent/knowledge", tags=["knowledge"])


def _service(request: Request) -> KnowledgeService:
    return request.app.state.knowledge_service


def _access(request: Request) -> KnowledgeAccessService:
    return KnowledgeAccessService(request.app.state.java_client)


def _trace_id(request: Request) -> str:
    return str(getattr(request.state, "trace_id", "") or "")


async def _load_document(service: KnowledgeService, document_id: UUID) -> dict:
    document = await service.get_document(str(document_id))
    if document is None:
        raise AppError(ErrorCode.NOT_FOUND, "knowledge document not found", stage="knowledge")
    return document


@router.get("/documents")
async def list_documents(
    request: Request,
    store_id: UUID | None = Query(default=None),
    doc_type: KnowledgeDocType | None = Query(default=None),
    status: KnowledgeDocumentStatus | None = Query(default=None),
    page: int = Query(default=1, ge=1),
    page_size: int = Query(default=20, ge=1, le=100),
    user: AuthenticatedUser = Depends(get_current_user),
):
    service = _service(request)
    access = _access(request)
    if store_id is not None:
        await access.require_store(
            user=user,
            store_id=str(store_id),
            trace_id=_trace_id(request),
            manage=False,
        )
        items, total = await service.list_documents(
            store_id=str(store_id),
            doc_type=doc_type,
            status=status,
            page=page,
            page_size=page_size,
        )
    else:
        access.require_platform_admin(user)
        items, total = await service.list_documents(
            global_scope=True,
            doc_type=doc_type,
            status=status,
            page=page,
            page_size=page_size,
        )
    return success_response(
        request,
        {"items": items, "total": total, "page": page, "page_size": page_size},
    )


@router.post("/documents")
async def create_document(
    request: Request,
    body: KnowledgeDocumentCreateRequest,
    user: AuthenticatedUser = Depends(get_current_user),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    service = _service(request)
    access = _access(request)
    store_id = str(body.store_id) if body.store_id is not None else None
    if store_id is None:
        access.require_platform_admin(user)
    else:
        await access.require_store(
            user=user,
            store_id=store_id,
            trace_id=_trace_id(request),
            manage=True,
        )
    document = await service.create_document(
        store_id=store_id,
        doc_type=body.doc_type,
        title=body.title,
        version=body.version,
        content=body.content,
        effective_from=body.effective_from,
        effective_to=body.effective_to,
        source=body.source,
        actor_id=user.user_id,
        idempotency_key=idempotency_key,
    )
    return success_response(request, document, status_code=201)


@router.get("/documents/{id}")
async def get_document(
    request: Request,
    id: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
):
    service = _service(request)
    document = await _load_document(service, id)
    await _access(request).require_document_access(
        user=user,
        document_any=document,
        trace_id=_trace_id(request),
        manage=False,
    )
    return success_response(request, document)


@router.put("/documents/{id}")
async def update_document(
    request: Request,
    body: KnowledgeDocumentUpdateRequest,
    id: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    service = _service(request)
    document = await _load_document(service, id)
    await _access(request).require_document_access(
        user=user,
        document_any=document,
        trace_id=_trace_id(request),
        manage=True,
    )
    updated = await service.update_document(
        str(id),
        updates=body.model_dump(exclude_unset=True),
        actor_id=user.user_id,
        idempotency_key=idempotency_key,
    )
    return success_response(request, updated)


@router.post("/documents/{id}/publish")
async def publish_document(
    request: Request,
    id: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    service = _service(request)
    document = await _load_document(service, id)
    await _access(request).require_document_access(
        user=user,
        document_any=document,
        trace_id=_trace_id(request),
        manage=True,
    )
    result = await service.publish_document(
        str(id),
        actor_id=user.user_id,
        idempotency_key=idempotency_key,
    )
    return success_response(request, result)


@router.post("/documents/{id}/archive")
async def archive_document(
    request: Request,
    id: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    service = _service(request)
    document = await _load_document(service, id)
    await _access(request).require_document_access(
        user=user,
        document_any=document,
        trace_id=_trace_id(request),
        manage=True,
    )
    result = await service.archive_document(
        str(id),
        actor_id=user.user_id,
        idempotency_key=idempotency_key,
    )
    return success_response(request, result)


@router.post("/documents/{id}/reindex")
async def reindex_document(
    request: Request,
    id: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    service = _service(request)
    document = await _load_document(service, id)
    await _access(request).require_document_access(
        user=user,
        document_any=document,
        trace_id=_trace_id(request),
        manage=True,
    )
    result = await service.reindex_document(
        str(id),
        actor_id=user.user_id,
        idempotency_key=idempotency_key,
    )
    return success_response(request, result)


@router.get("/documents/{id}/chunks")
async def list_chunks(
    request: Request,
    id: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
):
    service = _service(request)
    document = await _load_document(service, id)
    await _access(request).require_document_access(
        user=user,
        document_any=document,
        trace_id=_trace_id(request),
        manage=False,
    )
    items, total = await service.list_chunks(str(id))
    return success_response(request, {"items": items, "total": total})


@router.post("/search")
async def search_knowledge(
    request: Request,
    body: KnowledgeSearchRequest,
    user: AuthenticatedUser = Depends(get_current_user),
):
    service = _service(request)
    store_id = str(body.store_id) if body.store_id is not None else None
    if store_id is not None:
        await _access(request).require_store(
            user=user,
            store_id=store_id,
            trace_id=_trace_id(request),
            manage=False,
        )
    items = await service.search(
        query=body.query,
        store_id=store_id,
        doc_type=body.doc_type,
        top_k=body.top_k,
    )
    return success_response(request, {"query": body.query, "items": items})
