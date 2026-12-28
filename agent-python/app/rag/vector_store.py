"""Dense vector store abstraction with offline in-memory implementation."""
from __future__ import annotations

import math
from dataclasses import dataclass, field
from typing import Any, Protocol, Sequence

from app.rag.qdrant import QdrantStore


@dataclass(frozen=True)
class VectorPoint:
    id: str
    vector: list[float]
    payload: dict[str, Any]


@dataclass(frozen=True)
class VectorHit:
    id: str
    score: float
    payload: dict[str, Any] = field(default_factory=dict)


class VectorStoreError(RuntimeError):
    pass


class KnowledgeVectorStore(Protocol):
    async def ensure_collection(self, name: str, dimension: int) -> None: ...

    async def upsert(self, collection_name: str, points: Sequence[VectorPoint]) -> None: ...

    async def search(
        self,
        collection_name: str,
        vector: Sequence[float],
        *,
        limit: int,
        store_id: str | None,
        doc_type: str | None = None,
    ) -> list[VectorHit]: ...

    async def delete_document(self, collection_name: str, document_id: str) -> None: ...

    async def close(self) -> None: ...


def _cosine(left: Sequence[float], right: Sequence[float]) -> float:
    if len(left) != len(right):
        return 0.0
    dot = sum(a * b for a, b in zip(left, right, strict=False))
    left_norm = math.sqrt(sum(a * a for a in left))
    right_norm = math.sqrt(sum(b * b for b in right))
    if left_norm <= 0.0 or right_norm <= 0.0:
        return 0.0
    return float(dot / (left_norm * right_norm))


class InMemoryVectorStore:
    """Deterministic vector store used in fake/offline mode and tests."""

    def __init__(self) -> None:
        self._collections: dict[str, dict[str, Any]] = {}

    async def ensure_collection(self, name: str, dimension: int) -> None:
        if dimension <= 0:
            raise ValueError("dimension must be positive")
        existing = self._collections.get(name)
        if existing is not None and existing["dimension"] != dimension:
            raise VectorStoreError("collection dimension mismatch")
        self._collections.setdefault(name, {"dimension": dimension, "points": {}})

    async def upsert(self, collection_name: str, points: Sequence[VectorPoint]) -> None:
        collection = self._collections.get(collection_name)
        if collection is None:
            raise VectorStoreError("vector collection does not exist")
        for point in points:
            if len(point.vector) != collection["dimension"]:
                raise VectorStoreError("vector dimension mismatch")
            collection["points"][str(point.id)] = VectorPoint(
                id=str(point.id), vector=[float(v) for v in point.vector], payload=dict(point.payload)
            )

    async def search(
        self,
        collection_name: str,
        vector: Sequence[float],
        *,
        limit: int,
        store_id: str | None,
        doc_type: str | None = None,
    ) -> list[VectorHit]:
        if limit <= 0:
            return []
        collection = self._collections.get(collection_name)
        if collection is None:
            return []
        query = [float(v) for v in vector]
        if math.sqrt(sum(v * v for v in query)) <= 0.0:
            return []
        allowed_scopes = {"GLOBAL"}
        if store_id:
            allowed_scopes.add(str(store_id))
        hits: list[VectorHit] = []
        for point in collection["points"].values():
            payload = point.payload
            if payload.get("status") != "PUBLISHED":
                continue
            if payload.get("scope_key") not in allowed_scopes:
                continue
            if doc_type and payload.get("doc_type") != doc_type:
                continue
            score = _cosine(query, point.vector)
            if score <= 0.0:
                continue
            hits.append(VectorHit(id=point.id, score=score, payload=dict(payload)))
        hits.sort(key=lambda hit: (-hit.score, hit.id))
        return hits[:limit]

    async def delete_document(self, collection_name: str, document_id: str) -> None:
        collection = self._collections.get(collection_name)
        if collection is None:
            return
        to_delete = [
            point_id
            for point_id, point in collection["points"].items()
            if str(point.payload.get("document_id")) == str(document_id)
        ]
        for point_id in to_delete:
            collection["points"].pop(point_id, None)

    async def delete_collection(self, collection_name: str) -> None:
        self._collections.pop(collection_name, None)

    def point_count(self, collection_name: str) -> int:
        collection = self._collections.get(collection_name)
        return len(collection["points"]) if collection else 0

    def clear(self) -> None:
        self._collections.clear()

    async def close(self) -> None:
        return None


class QdrantKnowledgeVectorStore:
    """Adapter exposing the KnowledgeVectorStore protocol over QdrantStore."""

    def __init__(self, qdrant_store: QdrantStore) -> None:
        self.qdrant = qdrant_store

    async def ensure_collection(self, name: str, dimension: int) -> None:
        await self.qdrant.ensure_collection(name, dimension)

    async def upsert(self, collection_name: str, points: Sequence[VectorPoint]) -> None:
        await self.qdrant.upsert_points(collection_name, list(points))

    async def search(
        self,
        collection_name: str,
        vector: Sequence[float],
        *,
        limit: int,
        store_id: str | None,
        doc_type: str | None = None,
    ) -> list[VectorHit]:
        return await self.qdrant.search_points(
            collection_name,
            list(vector),
            limit=limit,
            store_id=store_id,
            doc_type=doc_type,
        )

    async def delete_document(self, collection_name: str, document_id: str) -> None:
        await self.qdrant.delete_document_points(collection_name, document_id)

    async def close(self) -> None:
        await self.qdrant.close()


def create_vector_store(settings: Any, qdrant_store: QdrantStore | None = None) -> KnowledgeVectorStore:
    backend = getattr(settings, "resolved_rag_vector_backend", None)
    if backend is None:
        backend = "memory" if str(getattr(settings, "embedding_backend", "fake")).lower() == "fake" else "qdrant"
    if backend == "memory":
        return InMemoryVectorStore()
    if backend == "qdrant":
        return QdrantKnowledgeVectorStore(qdrant_store or QdrantStore(settings))
    raise ValueError(f"unsupported rag vector backend: {backend}")


__all__ = [
    "InMemoryVectorStore",
    "KnowledgeVectorStore",
    "QdrantKnowledgeVectorStore",
    "VectorHit",
    "VectorPoint",
    "VectorStoreError",
    "create_vector_store",
]
