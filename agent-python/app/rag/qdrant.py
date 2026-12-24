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

    async def close(self) -> None:
        if self._client is not None:
            await self._client.close()
            if self._owns_client:
                self._client = None
