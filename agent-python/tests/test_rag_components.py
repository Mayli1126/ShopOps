from __future__ import annotations

import math
from uuid import uuid4

import pytest
from qdrant_client import models

from app.rag.bm25 import BM25Index
from app.rag.embeddings import (
    FakeEmbedder,
    LocalSentenceTransformerEmbedder,
    RagDependencyError,
    create_embedder,
    resolve_hf_cache_folder,
)
from app.rag.fusion import rrf_fuse
from app.rag.query_rewrite import normalize_query, rewrite_query
from app.rag.qdrant import QdrantStore
from app.rag.reranker import FakeReranker, LocalCrossEncoderReranker, create_reranker
from app.rag.vector_store import (
    InMemoryVectorStore,
    QdrantKnowledgeVectorStore,
    VectorPoint,
    VectorStoreError,
)
from tests.conftest import build_settings


def _dot(left: list[float], right: list[float]) -> float:
    return sum(a * b for a, b in zip(left, right, strict=False))


@pytest.mark.asyncio
async def test_fake_embedder_is_deterministic_and_semantic_lexical() -> None:
    embedder = FakeEmbedder(dimension=32)
    first = await embedder.embed_texts(["订单支付超时自动取消", "订单支付超时自动取消", "天气晴朗适合出游"])
    assert first[0] == first[1]
    assert len(first[0]) == 32
    assert math.isclose(math.sqrt(_dot(first[0], first[0])), 1.0, rel_tol=1e-6)
    assert _dot(first[0], first[0]) > _dot(first[0], first[2])
    assert math.isclose(_dot(first[2], first[2]), 1.0, rel_tol=1e-6)


def test_local_embedder_and_reranker_raise_clear_dependency_error_when_unavailable() -> None:
    import importlib.util

    if importlib.util.find_spec("sentence_transformers") is not None:
        pytest.skip("sentence-transformers is installed in this environment")
    with pytest.raises(RagDependencyError) as embed_exc:
        LocalSentenceTransformerEmbedder("BAAI/bge-small-zh-v1.5").dimension
    assert "sentence-transformers" in str(embed_exc.value)
    assert "EMBEDDING_BACKEND" in str(embed_exc.value)

    import asyncio

    with pytest.raises(RagDependencyError) as rerank_exc:
        asyncio.run(LocalCrossEncoderReranker("BAAI/bge-reranker-v2-m3").rerank("q", ["d"], 1))
    assert "sentence-transformers" in str(rerank_exc.value)
    assert "RERANKER_BACKEND" in str(rerank_exc.value)


def test_provider_factories_switch_by_config(tmp_path) -> None:
    settings = build_settings(tmp_path, embedding_backend="fake", reranker_backend="fake")
    assert isinstance(create_embedder(settings), FakeEmbedder)
    assert isinstance(create_reranker(settings), FakeReranker)
    assert settings.resolved_rag_vector_backend == "memory"
    local = build_settings(tmp_path, embedding_backend="local", reranker_backend="local")
    assert isinstance(create_embedder(local), LocalSentenceTransformerEmbedder)
    assert isinstance(create_reranker(local), LocalCrossEncoderReranker)
    assert local.resolved_rag_vector_backend == "qdrant"


def test_resolve_hf_cache_folder_handles_hub_layout(tmp_path) -> None:
    hub = tmp_path / "hub" / "models--BAAI--bge-small-zh-v1.5"
    hub.mkdir(parents=True)
    assert resolve_hf_cache_folder(tmp_path) == str(tmp_path / "hub")
    assert resolve_hf_cache_folder(tmp_path / "hub") == str(tmp_path / "hub")
    assert resolve_hf_cache_folder(None) is None


@pytest.mark.asyncio
async def test_fake_reranker_scores_lexical_overlap_and_respects_top_n() -> None:
    reranker = FakeReranker()
    docs = ["退款政策需要校验订单状态", "商品上架审核流程", "退款申请在七天内可提交"]
    hits = await reranker.rerank("退款申请", docs, 2)
    assert len(hits) == 2
    assert hits[0].index == 2
    assert hits[0].score > hits[1].score
    assert 1 not in [hit.index for hit in hits]
    empty_query_hits = await reranker.rerank("", docs, 2)
    assert all(hit.score == 0.0 for hit in empty_query_hits)
    empty = await reranker.rerank("退款", [], 5)
    assert empty == []


def test_rrf_fuse_combines_rankings_with_k() -> None:
    fused = rrf_fuse([["a", "b"], ["b", "c"]], k=60)
    scores = dict(fused)
    assert scores["b"] == pytest.approx(1 / 62 + 1 / 61)
    assert scores["a"] == pytest.approx(1 / 61)
    assert scores["c"] == pytest.approx(1 / 62)
    assert [chunk_id for chunk_id, _ in fused] == ["b", "a", "c"]
    with pytest.raises(ValueError):
        rrf_fuse([["a"]], k=0)


def test_query_rewrite_normalization_and_synonym_toggle() -> None:
    assert normalize_query("  退款\t 政策  ") == "退款 政策"
    rewritten = rewrite_query("退款政策", enabled=True)
    assert rewritten.startswith("退款政策")
    assert "退货" in rewritten
    assert rewrite_query("退款政策", enabled=False) == "退款政策"


def test_bm25_index_ranks_matching_chunks_and_handles_no_tokens() -> None:
    class Chunk:
        def __init__(self, chunk_id: str, title: str, content: str) -> None:
            self.chunk_id = chunk_id
            self.title = title
            self.content = content

    index = BM25Index(
        [
            Chunk("c1", "退款政策", "订单退款需要审核"),
            Chunk("c2", "商品政策", "商品上架需要审核"),
        ]
    )
    ranked = index.search("退款", 5)
    assert ranked and ranked[0][0] == "c1"
    assert index.search("zzzz不存在", 5) == []
    assert index.search("   ", 5) == []


@pytest.mark.asyncio
async def test_in_memory_vector_store_filters_scope_status_type_and_dimension() -> None:
    store = InMemoryVectorStore()
    await store.ensure_collection("knowledge_test", 3)
    await store.upsert(
        "knowledge_test",
        [
            VectorPoint("p1", [1.0, 0.0, 0.0], {"status": "PUBLISHED", "scope_key": "GLOBAL", "doc_type": "POLICY", "document_id": "d1"}),
            VectorPoint("p2", [1.0, 0.0, 0.0], {"status": "PUBLISHED", "scope_key": "store-a", "doc_type": "POLICY", "document_id": "d2"}),
            VectorPoint("p3", [1.0, 0.0, 0.0], {"status": "PUBLISHED", "scope_key": "store-b", "doc_type": "POLICY", "document_id": "d3"}),
            VectorPoint("p4", [1.0, 0.0, 0.0], {"status": "ARCHIVED", "scope_key": "GLOBAL", "doc_type": "POLICY", "document_id": "d4"}),
            VectorPoint("p5", [1.0, 0.0, 0.0], {"status": "PUBLISHED", "scope_key": "GLOBAL", "doc_type": "SOP", "document_id": "d5"}),
        ],
    )
    global_hits = await store.search("knowledge_test", [1.0, 0.0, 0.0], limit=10, store_id=None)
    assert [hit.id for hit in global_hits] == ["p1", "p5"]
    store_a_hits = await store.search(
        "knowledge_test", [1.0, 0.0, 0.0], limit=10, store_id="store-a", doc_type="POLICY"
    )
    assert [hit.id for hit in store_a_hits] == ["p1", "p2"]
    zero_hits = await store.search("knowledge_test", [0.0, 0.0, 0.0], limit=10, store_id="store-a")
    assert zero_hits == []
    await store.delete_document("knowledge_test", "d1")
    after_delete = await store.search("knowledge_test", [1.0, 0.0, 0.0], limit=10, store_id="store-a")
    assert [hit.id for hit in after_delete] == ["p2", "p5"]
    policy_only = await store.search(
        "knowledge_test", [1.0, 0.0, 0.0], limit=10, store_id="store-a", doc_type="POLICY"
    )
    assert [hit.id for hit in policy_only] == ["p2"]
    with pytest.raises(VectorStoreError):
        await store.ensure_collection("knowledge_test", 4)
    with pytest.raises(VectorStoreError):
        await store.upsert("missing", [VectorPoint("x", [1.0], {})])


@pytest.mark.asyncio
async def test_qdrant_vector_adapter_uses_store_methods(tmp_path) -> None:
    class FakeQdrant:
        def __init__(self) -> None:
            self.existing = {"knowledge_test"}
            self.upserted = []
            self.deleted = []
            self.filter = None

        async def collection_exists(self, name: str) -> bool:
            return name in self.existing

        async def create_collection(self, name, vectors_config):
            self.existing.add(name)

        async def upsert(self, *, collection_name, points, wait=True):
            self.upserted.extend(points)

        async def query_points(self, *, collection_name, query, query_filter, limit, with_payload=True):
            from types import SimpleNamespace

            self.filter = query_filter
            return SimpleNamespace(
                points=[
                    SimpleNamespace(id="p1", score=0.9, payload={"document_id": "d1"})
                ]
            )

        async def delete(self, *, collection_name, points_selector, wait=True):
            self.deleted.append(points_selector)

        async def close(self):
            return None

    settings = build_settings(tmp_path, qdrant_url="http://127.0.0.1:6333")
    fake = FakeQdrant()
    qdrant_store = QdrantStore(settings, client=fake)
    adapter = QdrantKnowledgeVectorStore(qdrant_store)
    await adapter.upsert("knowledge_test", [VectorPoint(str(uuid4()), [1.0, 0.0], {"document_id": "d1"})])
    assert len(fake.upserted) == 1 and fake.upserted[0].id
    hits = await adapter.search("knowledge_test", [1.0, 0.0], limit=5, store_id="store-a", doc_type="POLICY")
    assert len(hits) == 1 and hits[0].score == 0.9
    assert fake.filter is not None
    await adapter.delete_document("knowledge_test", "d1")
    assert len(fake.deleted) == 1
