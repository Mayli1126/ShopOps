"""Embedding provider abstraction: deterministic fake and lazy local models."""
from __future__ import annotations

import asyncio
import hashlib
import math
from pathlib import Path
from typing import Any, Protocol, Sequence

from app.rag.text import normalize_text, tokenize


class RagDependencyError(RuntimeError):
    """Optional local model/runtime dependency is missing or cannot be loaded."""


class Embedder(Protocol):
    model_name: str
    dimension: int

    async def embed_texts(self, texts: Sequence[str]) -> list[list[float]]: ...


def _normalize_vector(vector: list[float]) -> list[float]:
    norm = math.sqrt(sum(value * value for value in vector))
    if norm <= 0.0:
        return vector
    return [value / norm for value in vector]


class FakeEmbedder:
    """Deterministic hashing embedder for offline tests/CI."""

    def __init__(self, model_name: str = "fake-embedding", dimension: int = 128) -> None:
        if dimension <= 0:
            raise ValueError("dimension must be positive")
        self.model_name = model_name
        self.dimension = int(dimension)

    def _features(self, text: str) -> list[tuple[str, float]]:
        normalized = normalize_text(text).lower()
        tokens = tokenize(normalized)
        weighted: list[tuple[str, float]] = [(token, 3.0) for token in tokens]
        # Character bigrams add deterministic substring matching at lower weight.
        compact = "".join(ch for ch in normalized if not ch.isspace())
        for index in range(max(0, len(compact) - 1)):
            weighted.append((compact[index:index + 2], 0.5))
        return weighted

    def _embed_one(self, text: str) -> list[float]:
        vector = [0.0] * self.dimension
        for feature, weight in self._features(text):
            digest = hashlib.blake2b(feature.encode("utf-8"), digest_size=8).digest()
            bucket = int.from_bytes(digest, "big") % self.dimension
            vector[bucket] += weight
        return _normalize_vector(vector)

    async def embed_texts(self, texts: Sequence[str]) -> list[list[float]]:
        return [self._embed_one(str(text)) for text in texts]


def _contains_model_cache(path: Path) -> bool:
    try:
        return path.is_dir() and any(child.name.startswith("models--") for child in path.iterdir())
    except OSError:
        return False


def resolve_hf_cache_folder(cache_dir: Path | str | None) -> str | None:
    """Resolve HUGGINGFACE_CACHE_DIR to the models--* parent expected by sentence-transformers."""
    if not cache_dir:
        return None
    path = Path(cache_dir)
    hub_dir = path / "hub"
    if not _contains_model_cache(path) and _contains_model_cache(hub_dir):
        return str(hub_dir)
    return str(path)


class LocalSentenceTransformerEmbedder:
    """Lazy sentence-transformers embedder (BGE-small-zh by default)."""

    def __init__(self, model_name: str, cache_dir: Path | str | None = None) -> None:
        self.model_name = model_name
        self.cache_dir = resolve_hf_cache_folder(cache_dir)
        self._model: Any = None
        self._dimension: int | None = None

    def _load_model(self) -> Any:
        if self._model is not None:
            return self._model
        try:
            from sentence_transformers import SentenceTransformer  # type: ignore[import-not-found]
        except Exception as exc:
            raise RagDependencyError(
                "EMBEDDING_BACKEND=local requires sentence-transformers; install with "
                "`pip install -e '.[models]'` and mount the HuggingFace cache, or use EMBEDDING_BACKEND=fake"
            ) from exc
        try:
            kwargs: dict[str, Any] = {"local_files_only": True}
            if self.cache_dir:
                kwargs["cache_folder"] = self.cache_dir
            try:
                model = SentenceTransformer(self.model_name, **kwargs)
            except TypeError:
                # Older sentence-transformers releases may not accept local_files_only.
                kwargs.pop("local_files_only", None)
                try:
                    model = SentenceTransformer(self.model_name, **kwargs)
                except TypeError:
                    model = SentenceTransformer(self.model_name)
        except Exception as exc:
            raise RagDependencyError(
                f"failed to load embedding model {self.model_name}: {type(exc).__name__}"
            ) from exc
        getter = getattr(model, "get_embedding_dimension", None) or getattr(
            model, "get_sentence_embedding_dimension", None
        )
        dimension = getter() if callable(getter) else None
        if not isinstance(dimension, int) or dimension <= 0:
            raise RagDependencyError("embedding model returned an invalid dimension")
        self._model = model
        self._dimension = dimension
        return model

    @property
    def dimension(self) -> int:
        self._load_model()
        assert self._dimension is not None
        return self._dimension

    async def embed_texts(self, texts: Sequence[str]) -> list[list[float]]:
        model = self._load_model()
        inputs = [str(text) for text in texts]
        if not inputs:
            return []
        vectors = await asyncio.to_thread(
            model.encode,
            inputs,
            normalize_embeddings=True,
            convert_to_numpy=False,
        )
        result: list[list[float]] = []
        for vector in vectors:
            if hasattr(vector, "tolist"):
                vector = vector.tolist()
            result.append([float(value) for value in vector])
        return result


def create_embedder(settings: Any) -> Embedder:
    backend = str(getattr(settings, "embedding_backend", "fake")).strip().lower()
    model_name = str(getattr(settings, "embedding_model", "BAAI/bge-small-zh-v1.5"))
    if backend == "fake":
        return FakeEmbedder(model_name=model_name, dimension=128)
    if backend == "local":
        cache_dir = getattr(settings, "huggingface_cache_dir", None)
        return LocalSentenceTransformerEmbedder(model_name=model_name, cache_dir=cache_dir)
    raise ValueError(f"unsupported embedding backend: {backend}")


__all__ = [
    "Embedder",
    "FakeEmbedder",
    "LocalSentenceTransformerEmbedder",
    "RagDependencyError",
    "create_embedder",
]
