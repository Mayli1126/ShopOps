"""BM25 index over knowledge chunks using jieba tokenization."""
from __future__ import annotations

from typing import Any

from rank_bm25 import BM25L

from app.rag.text import tokenize


class BM25Index:
    """In-memory BM25 index over a snapshot of eligible chunks."""

    def __init__(self, chunks: list[Any]) -> None:
        self.chunk_ids = [str(chunk.chunk_id) for chunk in chunks]
        corpus: list[list[str]] = []
        for chunk in chunks:
            tokens = tokenize(f"{chunk.title} {chunk.content}")
            corpus.append(tokens if tokens else ["__empty__"])
        self._bm25 = BM25L(corpus) if corpus else None

    def search(self, query: str, top_k: int) -> list[tuple[str, float]]:
        if self._bm25 is None or top_k <= 0:
            return []
        query_tokens = tokenize(query)
        if not query_tokens:
            return []
        scores = self._bm25.get_scores(query_tokens)
        ranked = [
            (chunk_id, float(score))
            for chunk_id, score in zip(self.chunk_ids, scores, strict=False)
            if float(score) > 0.0
        ]
        ranked.sort(key=lambda item: (-item[1], item[0]))
        return ranked[:top_k]
