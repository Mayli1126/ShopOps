"""Qdrant client wrapper skeleton (health and collection management only)."""
from __future__ import annotations

import logging
import re
from typing import Any, Protocol

from qdrant_client import AsyncQdrantClient, models

from app.core.config import ShopOpsSettings
from app.observability.logging import log_event

logger = logging.getLogger("shopops.qdrant")

_COLLECTION_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")
_DISTANCES = {
    "cosine": models.Distance.COSINE,
    "dot": models.Distance.DOT,
    "euclid": models.Distance.EUCLID,
    "manhattan": models.Distance.MANHATTAN,
}


class QdrantClientProtocol(Protocol):
    async def get_collections(self) -> Any: ...

    async def collection_exists(self, collection_name: str) -> bool: ...

    async def create_collection(self, collection_name: str, vectors_config: Any) -> Any: ...

    async def close(self) -> Any: ...


def _validate_collection_name(name: str) -> str:
    if not isinstance(name, str) or not _COLLECTION_NAME_RE.fullmatch(name):
        raise ValueError("invalid Qdrant collection name")
    return name


class QdrantStore:
    """No business vectors are written in T03; T23 extends this wrapper."""

    def __init__(self, settings: ShopOpsSettings, *, client: QdrantClientProtocol | None = None) -> None:
        self._url = settings.qdrant_url
        self._client = client
        self._owns_client = client is None

    def _get_client(self) -> QdrantClientProtocol:
        if self._client is None:
            self._client = AsyncQdrantClient(url=self._url)
        return self._client

    async def health(self) -> bool:
        try:
            await self._get_client().get_collections()
            return True
        except Exception as exc:
            log_event(
                logger,
                logging.WARNING,
                "qdrant.health_failed",
                "qdrant health check failed",
                error_type=type(exc).__name__,
            )
            return False

    async def collection_exists(self, name: str) -> bool:
        _validate_collection_name(name)
        return bool(await self._get_client().collection_exists(name))

    async def ensure_collection(self, name: str, vector_size: int, distance: str = "Cosine") -> bool:
        _validate_collection_name(name)
        if not isinstance(vector_size, int) or vector_size <= 0:
            raise ValueError("vector_size must be a positive integer")
        distance_key = distance.lower()
        if distance_key not in _DISTANCES:
            raise ValueError("unsupported distance metric")
        client = self._get_client()
        if await client.collection_exists(name):
            return False
        await client.create_collection(
            collection_name=name,
            vectors_config=models.VectorParams(size=vector_size, distance=_DISTANCES[distance_key]),
        )
        return True

    async def upsert_points(self, collection_name: str, points: list[Any]) -> None:
        _validate_collection_name(collection_name)
        client = self._get_client()
        qdrant_points = []
        for point in points:
            point_id = point["id"] if isinstance(point, dict) else point.id
            vector = point["vector"] if isinstance(point, dict) else point.vector
            payload = point["payload"] if isinstance(point, dict) else point.payload
            qdrant_points.append(
                models.PointStruct(id=point_id, vector=list(vector), payload=dict(payload))
            )
        if qdrant_points:
            await client.upsert(collection_name=collection_name, points=qdrant_points, wait=True)

    async def search_points(
        self,
        collection_name: str,
        vector: list[float],
        *,
        limit: int = 10,
        store_id: str | None = None,
        doc_type: str | None = None,
    ) -> list[Any]:
        from app.rag.vector_store import VectorHit

        _validate_collection_name(collection_name)
        if limit <= 0:
            return []
        client = self._get_client()
        if not await client.collection_exists(collection_name):
            return []
        scope_conditions = [
            models.FieldCondition(key="scope_key", match=models.MatchValue(value="GLOBAL"))
        ]
        if store_id:
            scope_conditions.append(
                models.FieldCondition(key="scope_key", match=models.MatchValue(value=str(store_id)))
            )
        must: list[Any] = [
            models.FieldCondition(key="status", match=models.MatchValue(value="PUBLISHED")),
            models.Filter(should=scope_conditions),
        ]
        if doc_type:
            must.append(models.FieldCondition(key="doc_type", match=models.MatchValue(value=doc_type)))
        query_filter = models.Filter(must=must)
        response = await client.query_points(
            collection_name=collection_name,
            query=list(vector),
            query_filter=query_filter,
            limit=limit,
            with_payload=True,
        )
        points = getattr(response, "points", response)
        hits: list[VectorHit] = []
        for point in points or []:
            point_id = str(getattr(point, "id", ""))
            payload = getattr(point, "payload", None) or {}
            score = float(getattr(point, "score", 0.0))
            hits.append(VectorHit(id=point_id, score=score, payload=dict(payload)))
        return hits

    async def delete_document_points(self, collection_name: str, document_id: str) -> None:
        _validate_collection_name(collection_name)
        client = self._get_client()
        if not await client.collection_exists(collection_name):
            return
        selector = models.FilterSelector(
            filter=models.Filter(
                must=[
                    models.FieldCondition(
                        key="document_id",
                        match=models.MatchValue(value=str(document_id)),
                    )
                ]
            )
        )
        await client.delete(collection_name=collection_name, points_selector=selector, wait=True)

    async def close(self) -> None:
        if self._client is not None:
            await self._client.close()
            if self._owns_client:
                self._client = None
