"""Reranker abstraction: deterministic fake lexical scoring and lazy local cross-encoder."""
from __future__ import annotations

import asyncio
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Protocol, Sequence

from app.rag.embeddings import RagDependencyError, resolve_hf_cache_folder
from app.rag.text import normalize_text, tokenize


@dataclass(frozen=True)
class RerankHit:
    index: int
    score: float


class Reranker(Protocol):
    model_name: str

    async def rerank(
        self,
        query: str,
        documents: Sequence[str],
        top_n: int,
    ) -> list[RerankHit]: ...


class FakeReranker:
    """Deterministic lexical overlap reranker for offline tests/CI."""

    def __init__(self, model_name: str = "fake-reranker") -> None:
        self.model_name = model_name

    def _score(self, query: str, document: str) -> float:
        query_tokens = tokenize(query)
        if not query_tokens:
            return 0.0
        query_set = set(query_tokens)
        doc_set = set(tokenize(document))
        if not doc_set:
            return 0.0
        overlap = len(query_set & doc_set)
        if overlap == 0:
            return 0.0
        score = overlap / float(len(query_set))
        if normalize_text(query).lower() in normalize_text(document).lower():
            score += 0.5
        return float(score)

    async def rerank(
        self,
        query: str,
        documents: Sequence[str],
        top_n: int,
    ) -> list[RerankHit]:
        if top_n <= 0 or not documents:
            return []
        scored = [RerankHit(index=index, score=self._score(query, str(doc))) for index, doc in enumerate(documents)]
        scored.sort(key=lambda hit: (-hit.score, hit.index))
        return scored[:top_n]


class LocalCrossEncoderReranker:
    """Lazy sentence-transformers CrossEncoder reranker (BGE reranker by default)."""

    # BGE cross-encoder scores are sigmoid probabilities; below this floor a
    # candidate is treated as no-answer evidence and filtered out.
    relevance_floor = 0.01

    def __init__(self, model_name: str, cache_dir: Path | str | None = None) -> None:
        self.model_name = model_name
        self.cache_dir = resolve_hf_cache_folder(cache_dir)
        self._model: Any = None

    def _load_model(self) -> Any:
        if self._model is not None:
            return self._model
        try:
            from sentence_transformers import CrossEncoder  # type: ignore[import-not-found]
        except Exception as exc:
            raise RagDependencyError(
                "RERANKER_BACKEND=local requires sentence-transformers; install with "
                "`pip install -e '.[models]'` and mount the HuggingFace cache, or use RERANKER_BACKEND=fake"
            ) from exc
        try:
            kwargs: dict[str, Any] = {"local_files_only": True}
            if self.cache_dir:
                kwargs["cache_folder"] = self.cache_dir
            try:
                model = CrossEncoder(self.model_name, **kwargs)
            except TypeError:
                kwargs.pop("local_files_only", None)
                try:
                    model = CrossEncoder(self.model_name, **kwargs)
                except TypeError:
                    model = CrossEncoder(self.model_name)
        except Exception as exc:
            raise RagDependencyError(
                f"failed to load reranker model {self.model_name}: {type(exc).__name__}"
            ) from exc
        self._model = model
        return model

    async def rerank(
        self,
        query: str,
        documents: Sequence[str],
        top_n: int,
    ) -> list[RerankHit]:
        docs = [str(doc) for doc in documents]
        if top_n <= 0 or not docs:
            return []
        model = self._load_model()
        pairs = [(query, doc) for doc in docs]
        raw_scores = await asyncio.to_thread(model.predict, pairs)
        if hasattr(raw_scores, "tolist"):
            raw_scores = raw_scores.tolist()
        scores: list[float] = []
        for value in raw_scores:
            if isinstance(value, (list, tuple)):
                value = value[0]
            scores.append(float(value))
        hits = [RerankHit(index=index, score=score) for index, score in enumerate(scores)]
        hits.sort(key=lambda hit: (-hit.score, hit.index))
        return hits[:top_n]


def create_reranker(settings: Any) -> Reranker:
    backend = str(getattr(settings, "reranker_backend", "fake")).strip().lower()
    model_name = str(getattr(settings, "reranker_model", "BAAI/bge-reranker-v2-m3"))
    if backend == "fake":
        return FakeReranker(model_name=model_name)
    if backend == "local":
        cache_dir = getattr(settings, "huggingface_cache_dir", None)
        return LocalCrossEncoderReranker(model_name=model_name, cache_dir=cache_dir)
    raise ValueError(f"unsupported reranker backend: {backend}")


__all__ = [
    "FakeReranker",
    "LocalCrossEncoderReranker",
    "RagDependencyError",
    "RerankHit",
    "Reranker",
    "create_reranker",
]
