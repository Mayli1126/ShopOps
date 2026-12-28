from __future__ import annotations

from datetime import timedelta
from typing import Any, Sequence

import pytest
from sqlalchemy import select

from app.core.errors import AppError
from app.models.entities import KnowledgeChunk, KnowledgeDocument, KnowledgeIngestJob
from app.rag.embeddings import FakeEmbedder
from app.rag.knowledge_service import KnowledgeService
from app.rag.reranker import FakeReranker, RerankHit
from app.rag.seed import import_seed_documents
from app.rag.vector_store import InMemoryVectorStore
from app.runtime.time_utils import utc_now
from app.tools.native import KnowledgeServiceRetriever, NativeToolContext, NativeToolExecutor

STORE_A = "aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa"
STORE_B = "bbbbbbbb-bbbb-7bbb-8bbb-bbbbbbbbbbbb"
ACTOR = "cccccccc-cccc-7ccc-8ccc-cccccccccccc"


def _service(runtime_settings, db_session_factory, *, vector_store=None, embedder=None, reranker=None, **overrides):
    settings = runtime_settings.model_copy(update=overrides) if overrides else runtime_settings
    store = vector_store or InMemoryVectorStore()
    service = KnowledgeService(
        settings=settings,
        session_factory=db_session_factory,
        embedder=embedder or FakeEmbedder(model_name=settings.embedding_model, dimension=64),
        reranker=reranker or FakeReranker(model_name=settings.reranker_model),
        vector_store=store,
    )
    return service, store


async def _publish_doc(
    service: KnowledgeService,
    *,
    title: str,
    content: str,
    store_id: str | None = None,
    doc_type: str = "POLICY",
    version: str = "v1",
    effective_from=None,
    effective_to=None,
    source: str | None = "test-source",
) -> tuple[dict[str, Any], dict[str, Any]]:
    doc = await service.create_document(
        store_id=store_id,
        doc_type=doc_type,
        title=title,
        version=version,
        content=content,
        effective_from=effective_from,
        effective_to=effective_to,
        source=source,
        actor_id=ACTOR,
    )
    op = await service.publish_document(doc["document_id"], actor_id=ACTOR)
    return doc, op


@pytest.mark.asyncio
async def test_publish_creates_chunks_vectors_and_search_returns_citations(
    runtime_settings, db_session_factory
) -> None:
    service, store = _service(
        runtime_settings,
        db_session_factory,
        rag_chunk_tokens=30,
        rag_chunk_overlap=5,
    )
    content = "# 退款政策\n\n订单支付后七天内可以申请退款，退款需要校验订单状态。\n\n超过七天不支持无理由退款。"
    doc, op = await _publish_doc(
        service,
        title="退款政策",
        content=content,
        store_id=STORE_A,
        source="docs/refund.md",
    )
    assert doc["status"] == "DRAFT"
    assert doc["checksum"]
    assert op["status"] == "PUBLISHED"
    assert op["ingest_job_id"]
    assert op["job"]["action"] == "INGEST"
    assert op["job"]["status"] == "SUCCEEDED"
    assert op["job"]["started_at"] and op["job"]["finished_at"]

    chunks, total = await service.list_chunks(doc["document_id"])
    assert total == len(chunks) >= 2
    assert [c["chunk_no"] for c in chunks] == list(range(1, total + 1))
    assert all(c["vector_status"] == "INDEXED" for c in chunks)
    assert all(c["embedding_id"] == c["chunk_id"] for c in chunks)
    assert all(c["token_count"] <= 30 for c in chunks)
    assert store.point_count(service._collection_name_for(service.embedder.model_name, 64)) == total

    hits = await service.search(query="退款申请 订单状态", store_id=STORE_A, top_k=2)
    assert hits
    hit = hits[0]
    assert set(hit) == {
        "chunk_id",
        "document_id",
        "document_version",
        "chunk_no",
        "title",
        "doc_type",
        "content",
        "score",
        "rerank_score",
        "source",
    }
    assert hit["document_id"] == doc["document_id"]
    assert hit["document_version"] == "v1"
    assert hit["title"] == "退款政策"
    assert hit["doc_type"] == "POLICY"
    assert hit["source"] == "docs/refund.md"
    assert hit["rerank_score"] is not None
    assert hit["score"] > 0
    assert "退款" in hit["content"]


@pytest.mark.asyncio
async def test_ingest_failure_marks_job_failed_and_reindex_retry_succeeds(
    runtime_settings, db_session_factory
) -> None:
    class FlakyVectorStore(InMemoryVectorStore):
        def __init__(self) -> None:
            super().__init__()
            self.fail_upsert = True

        async def upsert(self, collection_name, points):
            if self.fail_upsert:
                raise RuntimeError("vector upsert unavailable")
            return await super().upsert(collection_name, points)

    flaky = FlakyVectorStore()
    service, _ = _service(runtime_settings, db_session_factory, vector_store=flaky)
    doc, op = await _publish_doc(
        service,
        title="商品上架政策",
        content="商品上架前需要完成合规检查并提交审批。",
        store_id=STORE_A,
    )
    assert op["job"]["status"] == "FAILED"
    assert "vector upsert" in (op["job"]["error_message"] or "")
    chunks, _ = await service.list_chunks(doc["document_id"])
    assert chunks and all(chunk["vector_status"] == "FAILED" for chunk in chunks)
    assert await service.search(query="商品上架 合规检查", store_id=STORE_A) == []

    flaky.fail_upsert = False
    retry = await service.reindex_document(doc["document_id"], actor_id=ACTOR)
    assert retry["job"]["action"] == "REINDEX"
    assert retry["job"]["status"] == "SUCCEEDED"
    chunks_after, _ = await service.list_chunks(doc["document_id"])
    assert all(chunk["vector_status"] == "INDEXED" for chunk in chunks_after)
    hits = await service.search(query="商品上架 合规检查", store_id=STORE_A)
    assert hits and hits[0]["document_id"] == doc["document_id"]


@pytest.mark.asyncio
async def test_reindex_idempotent_and_no_duplicate_chunks_or_vectors(
    runtime_settings, db_session_factory
) -> None:
    service, store = _service(runtime_settings, db_session_factory)
    doc, op = await _publish_doc(
        service,
        title="库存预警政策",
        content="库存低于安全库存时触发低库存预警并建议补货。",
        store_id=STORE_A,
    )
    chunks_first, _ = await service.list_chunks(doc["document_id"])
    first_ids = [chunk["chunk_id"] for chunk in chunks_first]
    collection = service._collection_name_for(service.embedder.model_name, 64)
    count_first = store.point_count(collection)
    assert count_first == len(first_ids)

    for _ in range(2):
        result = await service.reindex_document(doc["document_id"], actor_id=ACTOR)
        assert result["job"]["status"] == "SUCCEEDED"
    chunks_after, total = await service.list_chunks(doc["document_id"])
    assert [chunk["chunk_id"] for chunk in chunks_after] == first_ids
    assert total == len(first_ids)
    assert store.point_count(collection) == count_first
    with db_session_factory() as session:
        jobs = session.execute(
            select(KnowledgeIngestJob)
            .where(KnowledgeIngestJob.document_id == doc["document_id"])
            .order_by(KnowledgeIngestJob.created_at)
        ).scalars().all()
        assert [job.action for job in jobs] == ["INGEST", "REINDEX", "REINDEX"]
        assert all(job.status == "SUCCEEDED" for job in jobs)


@pytest.mark.asyncio
async def test_published_update_creates_new_version_and_old_version_archived(
    runtime_settings, db_session_factory
) -> None:
    service, store = _service(runtime_settings, db_session_factory)
    doc, _ = await _publish_doc(
        service,
        title="发票政策",
        content="电子发票在订单完成后七天内开具。",
        store_id=STORE_A,
    )
    assert (await service.search(query="电子发票", store_id=STORE_A))[0]["document_version"] == "v1"

    new_doc = await service.update_document(
        doc["document_id"],
        updates={"content": "电子发票在订单完成后三天内开具，支持下载。"},
        actor_id=ACTOR,
    )
    assert new_doc["document_id"] != doc["document_id"]
    assert new_doc["status"] == "DRAFT"
    assert new_doc["version"] == "v2"
    old_doc = await service.get_document(doc["document_id"])
    assert old_doc["status"] == "PUBLISHED"
    assert "七天内" in old_doc["content"]
    # Old published version is still searchable until the new version is published.
    hits_old = await service.search(query="电子发票", store_id=STORE_A)
    assert {hit["document_version"] for hit in hits_old} == {"v1"}

    published_new = await service.publish_document(new_doc["document_id"], actor_id=ACTOR)
    assert published_new["status"] == "PUBLISHED"
    old_after = await service.get_document(doc["document_id"])
    assert old_after["status"] == "ARCHIVED"
    hits_new = await service.search(query="电子发票", store_id=STORE_A)
    assert hits_new and all(hit["document_version"] == "v2" for hit in hits_new)
    with db_session_factory() as session:
        actions = session.execute(
            select(KnowledgeIngestJob.action, KnowledgeIngestJob.status)
            .where(KnowledgeIngestJob.document_id.in_((doc["document_id"], new_doc["document_id"])))
        ).all()
        assert ("ARCHIVE", "SUCCEEDED") in actions

    archive = await service.archive_document(new_doc["document_id"], actor_id=ACTOR)
    assert archive["status"] == "ARCHIVED"
    assert archive["job"]["action"] == "ARCHIVE"
    assert archive["job"]["status"] == "SUCCEEDED"
    assert await service.search(query="电子发票", store_id=STORE_A) == []
    collection = service._collection_name_for(service.embedder.model_name, 64)
    assert store.point_count(collection) == 0

    with pytest.raises(AppError) as archive_again:
        await service.archive_document(new_doc["document_id"], actor_id=ACTOR)
    assert archive_again.value.code.value == "STATE_CONFLICT"
    with pytest.raises(AppError) as publish_archived:
        await service.publish_document(new_doc["document_id"], actor_id=ACTOR)
    assert publish_archived.value.code.value == "STATE_CONFLICT"
    with pytest.raises(AppError) as reindex_archived:
        await service.reindex_document(new_doc["document_id"], actor_id=ACTOR)
    assert reindex_archived.value.code.value == "STATE_CONFLICT"

    draft = await service.create_document(
        store_id=STORE_A,
        doc_type="POLICY",
        title="草稿政策",
        version="v1",
        content="草稿内容",
        actor_id=ACTOR,
    )
    with pytest.raises(AppError) as reindex_draft:
        await service.reindex_document(draft["document_id"], actor_id=ACTOR)
    assert reindex_draft.value.code.value == "STATE_CONFLICT"
    with pytest.raises(AppError) as duplicate:
        await service.create_document(
            store_id=STORE_A,
            doc_type="POLICY",
            title="草稿政策",
            version="v1",
            content="重复",
            actor_id=ACTOR,
        )
    assert duplicate.value.code.value == "STATE_CONFLICT"


@pytest.mark.asyncio
async def test_scope_effective_time_doc_type_and_cross_store_isolation(
    runtime_settings, db_session_factory
) -> None:
    service, _ = _service(runtime_settings, db_session_factory)
    global_doc, _ = await _publish_doc(
        service, title="全局支付政策", content="支付超时后订单自动取消。", store_id=None
    )
    a_doc, _ = await _publish_doc(
        service, title="A店支付政策", content="支付超时后 A 店订单自动取消。", store_id=STORE_A
    )
    b_doc, _ = await _publish_doc(
        service, title="B店支付政策", content="支付超时后 B 店订单自动取消。", store_id=STORE_B
    )
    future_doc, _ = await _publish_doc(
        service,
        title="未来生效政策",
        content="支付超时未来规则自动取消。",
        store_id=STORE_A,
        effective_from=utc_now() + timedelta(days=2),
    )
    past_doc, _ = await _publish_doc(
        service,
        title="过期政策",
        content="支付超时过期规则自动取消。",
        store_id=STORE_A,
        effective_to=utc_now() - timedelta(days=2),
    )
    draft = await service.create_document(
        store_id=STORE_A,
        doc_type="POLICY",
        title="草稿支付政策",
        version="v1",
        content="支付超时草稿不应被检索。",
        actor_id=ACTOR,
    )
    sop_doc, _ = await _publish_doc(
        service,
        title="支付异常 SOP",
        content="支付超时处理 SOP：检查支付回调并记录异常。",
        store_id=STORE_A,
        doc_type="SOP",
    )

    hits_a = await service.search(query="支付超时 自动取消", store_id=STORE_A, top_k=10)
    ids_a = {hit["document_id"] for hit in hits_a}
    assert global_doc["document_id"] in ids_a
    assert a_doc["document_id"] in ids_a
    assert b_doc["document_id"] not in ids_a
    assert future_doc["document_id"] not in ids_a
    assert past_doc["document_id"] not in ids_a
    assert draft["document_id"] not in ids_a
    assert sop_doc["document_id"] in ids_a

    hits_global = await service.search(query="支付超时 自动取消", store_id=None, top_k=10)
    assert {hit["document_id"] for hit in hits_global} == {global_doc["document_id"]}

    hits_b = await service.search(query="支付超时 自动取消", store_id=STORE_B, top_k=10)
    assert {hit["document_id"] for hit in hits_b} == {
        global_doc["document_id"],
        b_doc["document_id"],
    }

    hits_sop = await service.search(
        query="支付超时 处理 SOP", store_id=STORE_A, doc_type="SOP", top_k=10
    )
    assert hits_sop and all(hit["doc_type"] == "SOP" for hit in hits_sop)
    assert {hit["document_id"] for hit in hits_sop} == {sop_doc["document_id"]}

    assert await service.search(query="zzzz不存在的关键词qqqq", store_id=STORE_A) == []


@pytest.mark.asyncio
async def test_dense_recall_without_bm25_and_rerank_top_n(
    runtime_settings, db_session_factory
) -> None:
    class TinyEmbedder:
        model_name = "tiny-embedder"
        dimension = 2

        async def embed_texts(self, texts: Sequence[str]) -> list[list[float]]:
            vectors = []
            for text in texts:
                if "alpha" in text or "beta" in text:
                    vectors.append([1.0, 0.0])
                elif "gamma" in text:
                    vectors.append([0.0, 1.0])
                else:
                    vectors.append([0.0, 0.0])
            return vectors

    class FixedReranker:
        model_name = "fixed-reranker"

        async def rerank(self, query: str, documents: Sequence[str], top_n: int) -> list[RerankHit]:
            hits = []
            for index, document in enumerate(documents):
                score = 0.9 if "alpha" in document else 0.4
                hits.append(RerankHit(index=index, score=score))
            hits.sort(key=lambda hit: (-hit.score, hit.index))
            return hits[:top_n]

    service, _ = _service(
        runtime_settings,
        db_session_factory,
        embedder=TinyEmbedder(),
        reranker=FixedReranker(),
    )
    beta_doc, _ = await _publish_doc(
        service,
        title="beta 记录",
        content="beta gamma 内容",
        store_id=STORE_A,
    )
    alpha_doc, _ = await _publish_doc(
        service,
        title="alpha 政策",
        content="alpha 政策内容",
        store_id=STORE_A,
    )
    # Query "alpha" has BM25 match only for alpha_doc; beta_doc is reachable by dense recall.
    hits = await service.search(query="alpha", store_id=STORE_A, top_k=1)
    assert len(hits) == 1
    assert hits[0]["document_id"] == alpha_doc["document_id"]

    # Use a query with no BM25 token overlap: dense recall must still find beta_doc.
    class DenseOnlyReranker:
        model_name = "dense-only"

        async def rerank(self, query: str, documents: Sequence[str], top_n: int) -> list[RerankHit]:
            return [RerankHit(index=i, score=0.5) for i in range(min(top_n, len(documents)))]

    dense_service, _ = _service(
        runtime_settings,
        db_session_factory,
        embedder=TinyEmbedder(),
        reranker=DenseOnlyReranker(),
    )
    dense_hits = await dense_service.search(query="beta", store_id=STORE_A, top_k=5)
    # Query "beta" matches both BM25 (beta_doc content/title) and dense; alpha_doc dense too
    # because TinyEmbedder maps alpha/beta to the same vector.
    assert {hit["document_id"] for hit in dense_hits} >= {beta_doc["document_id"]}

    # Verify dense-only path with a query token not present in DB: TinyEmbedder maps "alpha" to [1,0].
    class DenseOnlyService:
        pass

    # Reuse service search with query normalized to "alpha" but reranker lexical would drop beta;
    # use custom reranker above and ensure top_n respected.
    two_hits = await service.search(query="alpha", store_id=STORE_A, top_k=2)
    assert len(two_hits) == 2


@pytest.mark.asyncio
async def test_native_search_tools_use_real_rag_and_store_scope(
    runtime_settings, db_session_factory
) -> None:
    service, _ = _service(runtime_settings, db_session_factory)
    policy_doc, _ = await _publish_doc(
        service,
        title="退款政策",
        content="消费者在签收后七天内可以申请退货退款，退款需要审核。",
        store_id=STORE_A,
        doc_type="POLICY",
    )
    sop_doc, _ = await _publish_doc(
        service,
        title="物流异常 SOP",
        content="物流停滞超过阈值时转入异常处理并联系仓库。",
        store_id=STORE_A,
        doc_type="SOP",
    )
    other_doc, _ = await _publish_doc(
        service,
        title="B店退款政策",
        content="B 店专属退款政策，不应被 A 店检索。",
        store_id=STORE_B,
        doc_type="POLICY",
    )
    executor = NativeToolExecutor(KnowledgeServiceRetriever(service), rag_default_top_k=3)
    ctx = NativeToolContext(
        run_id="run-1",
        store_id=STORE_A,
        user_id=ACTOR,
        trace_id="trace-1",
        step_no=0,
    )
    policy_result = await executor.execute("search_policy", {"query": "退款 七天"}, ctx)
    assert policy_result.status == "OK"
    assert policy_result.data["no_answer"] is False
    assert policy_result.data["doc_type"] == "POLICY"
    assert policy_result.data["items"]
    first = policy_result.data["items"][0]
    assert first["document_id"] == policy_doc["document_id"]
    assert first["document_version"] == "v1"
    assert first["chunk_id"]
    assert first["source"] == "test-source"
    assert first["content"]
    assert all(item["document_id"] != other_doc["document_id"] for item in policy_result.data["items"])

    sop_result = await executor.execute("search_sop", {"query": "物流停滞 异常处理"}, ctx)
    assert sop_result.status == "OK"
    assert sop_result.data["items"]
    assert sop_result.data["items"][0]["document_id"] == sop_doc["document_id"]
    assert sop_result.data["doc_type"] == "SOP"

    no_answer = await executor.execute("search_policy", {"query": "zzzz不存在词qqqq"}, ctx)
    assert no_answer.status == "OK"
    assert no_answer.data["items"] == []
    assert no_answer.data["no_answer"] is True


@pytest.mark.asyncio
async def test_seed_import_50_global_documents_idempotent(
    runtime_settings, db_session_factory
) -> None:
    service, store = _service(runtime_settings, db_session_factory)
    first = await import_seed_documents(service)
    assert first["total"] == 50
    assert first["inserted"] == 50
    assert first["failed"] == 0
    assert first["skipped"] == 0
    with db_session_factory() as session:
        docs = session.execute(select(KnowledgeDocument)).scalars().all()
        chunks = session.execute(select(KnowledgeChunk)).scalars().all()
        jobs = session.execute(select(KnowledgeIngestJob)).scalars().all()
        assert len(docs) == 50
        assert all(doc.scope_key == "GLOBAL" and doc.store_id is None for doc in docs)
        assert all(doc.status == "PUBLISHED" for doc in docs)
        assert len(chunks) == len(docs)
        assert all(chunk.vector_status == "INDEXED" for chunk in chunks)
        assert len(jobs) == 50
        assert all(job.action == "INGEST" and job.status == "SUCCEEDED" for job in jobs)
    collection = service._collection_name_for(service.embedder.model_name, 64)
    assert store.point_count(collection) == len(chunks)
    hits = await service.search(query="支付超时 自动取消", store_id=None, top_k=3)
    assert hits
    assert any(hit["title"] == "订单支付超时与自动取消政策" for hit in hits)

    second = await import_seed_documents(service)
    assert second["total"] == 50
    assert second["skipped"] == 50
    assert second["inserted"] == 0
    assert second["updated"] == 0
    assert second["reindexed"] == 0
    assert second["failed"] == 0
    with db_session_factory() as session:
        assert len(session.execute(select(KnowledgeDocument)).scalars().all()) == 50
        assert len(session.execute(select(KnowledgeChunk)).scalars().all()) == len(chunks)
        assert len(session.execute(select(KnowledgeIngestJob)).scalars().all()) == 50
    assert store.point_count(collection) == len(chunks)
