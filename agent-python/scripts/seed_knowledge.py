#!/usr/bin/env python
"""Import T19 policy/SOP seed documents into shopops_agent + vector index.

Usage:
  python scripts/seed_knowledge.py [--seed-file /path/to/policy-sop-seed.json]
"""
from __future__ import annotations

import argparse
import asyncio
import json
import sys
from pathlib import Path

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


async def _run(seed_file: str | None) -> dict:
    settings = load_settings()
    engine = create_db_engine(settings)
    session_factory = create_session_factory(engine)
    qdrant_store = QdrantStore(settings)
    vector_store = create_vector_store(settings, qdrant_store)
    service = KnowledgeService(
        settings=settings,
        session_factory=session_factory,
        embedder=create_embedder(settings),
        reranker=create_reranker(settings),
        vector_store=vector_store,
    )
    try:
        return await import_seed_documents(service, seed_file)
    finally:
        await service.close()
        await qdrant_store.close()
        engine.dispose()


def main() -> int:
    parser = argparse.ArgumentParser(description="Import T19 knowledge seed documents")
    parser.add_argument("--seed-file", default=None, help="Path to policy-sop-seed.json")
    args = parser.parse_args()
    summary = asyncio.run(_run(args.seed_file))
    print(json.dumps(summary, ensure_ascii=False))
    return 1 if summary.get("failed", 0) else 0


if __name__ == "__main__":
    raise SystemExit(main())
