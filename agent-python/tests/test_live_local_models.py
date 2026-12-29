"""Gated real local Embedding/Reranker smoke test (skipped by default).

Run with:
  LIVE_LOCAL_MODELS=1 HUGGINGFACE_CACHE_DIR=D:/AppData/huggingface_data/huggingface \
    .venv/Scripts/python.exe -m pytest -q tests/test_live_local_models.py
The models load strictly offline from the mounted/cached HuggingFace snapshot.
"""
from __future__ import annotations

import importlib.util
import os

import pytest

from app.rag.embeddings import LocalSentenceTransformerEmbedder
from app.rag.reranker import LocalCrossEncoderReranker

pytestmark = pytest.mark.integration


@pytest.mark.asyncio
async def test_live_local_embedding_and_reranker_offline_smoke() -> None:
    if os.environ.get("LIVE_LOCAL_MODELS", "").strip() not in {"1", "true", "yes"}:
        pytest.skip("live local model smoke skipped; set LIVE_LOCAL_MODELS=1")
    if importlib.util.find_spec("sentence_transformers") is None:
        pytest.skip("sentence-transformers is not installed")
    cache_dir = os.environ.get("HUGGINGFACE_CACHE_DIR", "").strip() or None
    embed_model = os.environ.get("EMBEDDING_MODEL", "BAAI/bge-small-zh-v1.5").strip()
    rerank_model = os.environ.get("RERANKER_MODEL", "BAAI/bge-reranker-v2-m3").strip()

    embedder = LocalSentenceTransformerEmbedder(embed_model, cache_dir=cache_dir)
    vectors = await embedder.embed_texts(["退款申请需要校验订单状态", "商品上架需要合规审核"])
    assert len(vectors) == 2 and len(vectors[0]) == embedder.dimension
    assert embedder.dimension >= 64
    assert sum(v * v for v in vectors[0]) == pytest.approx(1.0, rel=1e-3)

    reranker = LocalCrossEncoderReranker(rerank_model, cache_dir=cache_dir)
    docs = ["订单支付后七天内可申请退款", "商品标题需要避免夸大宣传"]
    hits = await reranker.rerank("退款申请怎么处理", docs, 2)
    assert len(hits) == 2
    assert hits[0].index == 0
    assert hits[0].score > hits[1].score
