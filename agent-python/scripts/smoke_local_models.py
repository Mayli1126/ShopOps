#!/usr/bin/env python
"""Real local Embedding/Reranker + T19 seed + RAG search smoke (no secrets printed).

Example (PowerShell/Git Bash env vars):
  EMBEDDING_BACKEND=local RERANKER_BACKEND=local \
  EMBEDDING_MODEL=BAAI/bge-small-zh-v1.5 RERANKER_MODEL=BAAI/bge-reranker-v2-m3 \
  HUGGINGFACE_CACHE_DIR=D:/AppData/huggingface_data/huggingface \
  RAG_VECTOR_BACKEND=qdrant QDRANT_URL=http://127.0.0.1:6333 \
  python scripts/smoke_local_models.py \
    --seed-file /seed/policy-sop-seed.json
"""
from __future__ import annotations

import argparse
import asyncio
import json
import sys
import time
from pathlib import Path
from typing import Any

AGENT_ROOT = Path(__file__).resolve().parents[1]
if str(AGENT_ROOT) not in sys.path:
    sys.path.insert(0, str(AGENT_ROOT))

from app.core.config import load_settings  # noqa: E402
from app.db.session import create_db_engine, create_session_factory  # noqa: E402
from app.rag.embeddings import create_embedder  # noqa: E402
from app.rag.knowledge_service import KnowledgeService  # noqa: E402
from app.rag.qdrant import QdrantStore  # noqa: E402
from app.rag.reranker import create_reranker  # noqa: E402
from app.rag.seed import import_seed_documents  # noqa: E402
from app.rag.vector_store import create_vector_store  # noqa: E402

DEFAULT_QUERIES = (
    ("POLICY", "订单支付超时多久自动取消"),
    ("POLICY", "未发货订单如何申请仅退款"),
    ("SOP", "退货质检不合格怎么处理"),
    ("POLICY", "安全库存与采购建议规则是什么"),
    ("SOP", "库存盘点调整怎么操作"),
    ("POLICY", "火星基地量子通信维护条款"),
)


async def _run(args: argparse.Namespace) -> dict[str, Any]:
    settings = load_settings()
    engine = create_db_engine(settings)
    session_factory = create_session_factory(engine)
    qdrant_store = QdrantStore(settings)
    vector_store = create_vector_store(settings, qdrant_store)
    embedder = create_embedder(settings)
    reranker = create_reranker(settings)
    service = KnowledgeService(
        settings=settings,
        session_factory=session_factory,
        embedder=embedder,
        reranker=reranker,
        vector_store=vector_store,
    )
    summary: dict[str, Any] = {
        "embedding_backend": settings.embedding_backend,
        "embedding_model": embedder.model_name,
        "reranker_backend": settings.reranker_backend,
        "reranker_model": reranker.model_name,
        "huggingface_cache_dir": str(settings.huggingface_cache_dir) if settings.huggingface_cache_dir else None,
        "vector_backend": settings.resolved_rag_vector_backend,
    }
    try:
        t0 = time.perf_counter()
        vectors = await embedder.embed_texts(["退款申请需要校验订单状态", "商品上架需要合规审核"])
        summary["embedding_load_and_encode_ms"] = round((time.perf_counter() - t0) * 1000, 1)
        summary["embedding_dimension"] = getattr(embedder, "dimension", len(vectors[0]) if vectors else None)
        summary["embedding_vector_count"] = len(vectors)

        t0 = time.perf_counter()
        hits = await reranker.rerank(
            "退款申请怎么处理",
            ["订单支付后七天内可申请退款", "商品标题需要避免夸大宣传"],
            2,
        )
        summary["reranker_load_and_score_ms"] = round((time.perf_counter() - t0) * 1000, 1)
        summary["rerank_smoke"] = [{"index": hit.index, "score": round(float(hit.score), 6)} for hit in hits]

        if args.seed_file:
            t0 = time.perf_counter()
            seed_summary = await import_seed_documents(service, args.seed_file)
            summary["seed_ms"] = round((time.perf_counter() - t0) * 1000, 1)
            summary["seed"] = seed_summary

        queries: list[dict[str, Any]] = []
        raw_queries = list(args.query or [])
        if not raw_queries:
            raw_queries = [f"{doc_type}:{text}" for doc_type, text in DEFAULT_QUERIES]
        for raw in raw_queries:
            doc_type = None
            text = raw
            if ":" in raw and raw.split(":", 1)[0] in {"POLICY", "SOP"}:
                doc_type, text = raw.split(":", 1)
            t0 = time.perf_counter()
            items = await service.search(query=text, store_id=None, doc_type=doc_type, top_k=args.top_k)
            elapsed_ms = round((time.perf_counter() - t0) * 1000, 1)
            queries.append(
                {
                    "query": text,
                    "doc_type": doc_type,
                    "elapsed_ms": elapsed_ms,
                    "returned": len(items),
                    "no_answer": len(items) == 0,
                    "items": [
                        {
                            "document_id": item.get("document_id"),
                            "document_version": item.get("document_version"),
                            "chunk_id": item.get("chunk_id"),
                            "chunk_no": item.get("chunk_no"),
                            "title": item.get("title"),
                            "doc_type": item.get("doc_type"),
                            "score": round(float(item.get("score") or 0.0), 6),
                            "rerank_score": round(float(item.get("rerank_score") or 0.0), 6),
                        }
                        for item in items
                    ],
                }
            )
        summary["queries"] = queries
        return summary
    finally:
        await service.close()
        await qdrant_store.close()
        engine.dispose()


def main() -> int:
    parser = argparse.ArgumentParser(description="Smoke local Embedding/Reranker + RAG search")
    parser.add_argument("--seed-file", default=None, help="Optional policy-sop-seed.json to import")
    parser.add_argument("--query", action="append", default=None, help="[POLICY|SOP]:query (repeatable)")
    parser.add_argument("--top-k", type=int, default=3)
    args = parser.parse_args()
    result = asyncio.run(_run(args))
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
