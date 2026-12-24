from __future__ import annotations

from pathlib import Path
from typing import Any

import pytest
from qdrant_client import models

from app.rag.qdrant import QdrantStore
from tests.conftest import build_settings


class FakeQdrantClient:
    def __init__(self, *, existing: set[str] | None = None, fail_health: bool = False) -> None:
        self.existing = set(existing or set())
        self.fail_health = fail_health
        self.created: list[tuple[str, Any]] = []
        self.closed = False

    async def get_collections(self) -> Any:
        if self.fail_health:
            raise RuntimeError("qdrant unavailable")
        return {"collections": [{"name": name} for name in sorted(self.existing)]}

    async def collection_exists(self, collection_name: str) -> bool:
        return collection_name in self.existing

    async def create_collection(self, collection_name: str, vectors_config: Any) -> Any:
        self.created.append((collection_name, vectors_config))
        self.existing.add(collection_name)
        return True

    async def close(self) -> None:
        self.closed = True


@pytest.mark.asyncio
async def test_health_uses_client_and_handles_failure(tmp_path: Path) -> None:
    settings = build_settings(tmp_path)
    healthy = FakeQdrantClient()
    store = QdrantStore(settings, client=healthy)
    assert await store.health() is True

    unhealthy = QdrantStore(settings, client=FakeQdrantClient(fail_health=True))
    assert await unhealthy.health() is False


@pytest.mark.asyncio
async def test_collection_helpers_are_idempotent_and_validate_input(tmp_path: Path) -> None:
    settings = build_settings(tmp_path)
    fake = FakeQdrantClient(existing={"existing"})
    store = QdrantStore(settings, client=fake)

    assert await store.collection_exists("existing") is True
    assert await store.collection_exists("missing") is False
    assert await store.ensure_collection("existing", 8) is False

    assert await store.ensure_collection("knowledge_v1", 8, "Cosine") is True
    assert len(fake.created) == 1
    name, params = fake.created[0]
    assert name == "knowledge_v1"
    assert isinstance(params, models.VectorParams)
    assert params.size == 8
    assert params.distance == models.Distance.COSINE

    assert await store.ensure_collection("knowledge_v1", 8) is False

    with pytest.raises(ValueError):
        await store.collection_exists("../bad name")
    with pytest.raises(ValueError):
        await store.ensure_collection("ok_name", 0)
    with pytest.raises(ValueError):
        await store.ensure_collection("ok_name", 8, "unknown")

    await store.close()
    assert fake.closed is True
