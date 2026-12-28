"""Vector sample index for 9 customer-service intents (separate from knowledge collections)."""
from __future__ import annotations

import hashlib
import math
import re
from typing import Any

from app.intent.examples import INTENT_EXAMPLES
from app.rag.embeddings import Embedder, FakeEmbedder

_COLLECTION_SLUG_RE = re.compile(r"[^a-z0-9]+")


def intent_collection_name(embedding_model: str, dimension: int) -> str:
    """Dedicated `intent_*` collection; never collides with knowledge_* collections."""
    slug = _COLLECTION_SLUG_RE.sub("_", str(embedding_model).lower()).strip("_") or "model"
    name = f"intent_{slug}_{int(dimension)}"
    if len(name) > 64:
        digest = hashlib.sha256(f"{embedding_model}:{dimension}".encode("utf-8")).hexdigest()[:16]
        name = f"intent_{digest}_{int(dimension)}"
    return name


def _cosine(left: list[float], right: list[float]) -> float:
    if not left or len(left) != len(right):
        return 0.0
    dot = sum(a * b for a, b in zip(left, right, strict=False))
    left_norm = math.sqrt(sum(a * a for a in left))
    right_norm = math.sqrt(sum(b * b for b in right))
    if left_norm <= 0.0 or right_norm <= 0.0:
        return 0.0
    return max(0.0, min(1.0, dot / (left_norm * right_norm)))


class IntentExampleIndex:
    """Embedding-based intent sample index; Fake backend deterministic, local backend lazy-loading."""

    def __init__(
        self,
        embedder: Embedder,
        examples: dict[str, tuple[str, ...]] | None = None,
    ) -> None:
        self.embedder = embedder
        self.examples = examples or INTENT_EXAMPLES
        self._vectors: dict[str, list[list[float]]] | None = None
        self._dimension: int | None = None
        self._collection_name: str | None = None
        self.vector_scale = 1.0

    @property
    def collection_name(self) -> str:
        if self._collection_name is not None:
            return self._collection_name
        dimension = self._dimension if self._dimension is not None else int(self.embedder.dimension)
        self._collection_name = intent_collection_name(self.embedder.model_name, dimension)
        return self._collection_name

    async def ensure_indexed(self) -> None:
        if self._vectors is not None:
            return
        pairs: list[tuple[str, str]] = []
        for intent, phrases in self.examples.items():
            for phrase in phrases:
                pairs.append((intent, phrase))
        vectors = await self.embedder.embed_texts([phrase for _, phrase in pairs])
        grouped: dict[str, list[list[float]]] = {intent: [] for intent in self.examples}
        for (intent, _phrase), vector in zip(pairs, vectors, strict=False):
            grouped.setdefault(intent, []).append([float(value) for value in vector])
        if vectors:
            self._dimension = len(vectors[0])
            self._collection_name = intent_collection_name(self.embedder.model_name, self._dimension)
        self._vectors = grouped

    async def score(self, text: str) -> dict[str, float]:
        await self.ensure_indexed()
        assert self._vectors is not None
        query_vectors = await self.embedder.embed_texts([text])
        if not query_vectors:
            return {intent: 0.0 for intent in self._vectors}
        query_vector = [float(value) for value in query_vectors[0]]
        if not any(value != 0.0 for value in query_vector):
            return {intent: 0.0 for intent in self._vectors}
        scores: dict[str, float] = {}
        for intent, vectors in self._vectors.items():
            best = 0.0
            for vector in vectors:
                similarity = _cosine(query_vector, vector)
                if similarity > best:
                    best = similarity
            scores[intent] = round(min(1.0, best * self.vector_scale), 4)
        return scores


__all__ = ["IntentExampleIndex", "intent_collection_name"]
