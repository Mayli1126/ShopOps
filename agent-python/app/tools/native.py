"""AGENT_NATIVE read/compute handler framework (no business DB access)."""
from __future__ import annotations

import hashlib
import inspect
import json
from dataclasses import dataclass
from typing import Any, Protocol

from app.core.errors import ErrorCode
from app.tools.contracts import ToolGatewayResult


class KnowledgeRetriever(Protocol):
    async def search(self, query: str, *, store_id: str, top_k: int, doc_type: str | None = None) -> list[dict[str, Any]]: ...


class PendingRagRetriever:
    """Fallback retriever used when no KnowledgeService is wired (returns no evidence)."""

    async def search(
        self, query: str, *, store_id: str, top_k: int, doc_type: str | None = None
    ) -> list[dict[str, Any]]:
        return []


EmptyRagRetriever = PendingRagRetriever


class KnowledgeServiceRetriever:
    """Adapter from KnowledgeService.search to the native tool retriever protocol."""

    def __init__(self, knowledge_service: Any) -> None:
        self.knowledge_service = knowledge_service

    async def search(
        self,
        query: str,
        *,
        store_id: str,
        top_k: int,
        doc_type: str | None = None,
    ) -> list[dict[str, Any]]:
        return await self.knowledge_service.search(
            query=query,
            store_id=store_id,
            doc_type=doc_type,
            top_k=top_k,
        )


@dataclass(frozen=True)
class NativeToolContext:
    run_id: str
    store_id: str
    user_id: str
    trace_id: str
    step_no: int
    agent_name: str | None = None


def _accepts_doc_type(retriever: Any) -> bool:
    try:
        parameters = inspect.signature(retriever.search).parameters
    except (TypeError, ValueError):
        return False
    if "doc_type" in parameters:
        return True
    return any(param.kind == inspect.Parameter.VAR_KEYWORD for param in parameters.values())


class NativeToolExecutor:
    """Deterministic local read-only/compute tools.

    The native executor receives no SQLAlchemy session: it cannot write business data.
    `search_policy`/`search_sop` delegate to the RAG retriever/KnowledgeService; no
    policy content is fabricated when retrieval returns no reliable evidence.
    """

    def __init__(self, retriever: KnowledgeRetriever | None = None, *, rag_default_top_k: int = 8) -> None:
        self.retriever: KnowledgeRetriever = retriever or EmptyRagRetriever()
        self.rag_default_top_k = rag_default_top_k

    def handles(self, name: str) -> bool:
        return name in {"generate_listing", "search_policy", "search_sop"}

    async def execute(self, name: str, args: dict[str, Any], ctx: NativeToolContext) -> ToolGatewayResult:
        if name == "generate_listing":
            return self._generate_listing(args)
        if name in {"search_policy", "search_sop"}:
            return await self._search_knowledge(name, args, ctx)
        return ToolGatewayResult(
            status="FAILED",
            error_code=ErrorCode.TOOL_NOT_FOUND.value,
            message="native tool handler not found",
        )

    @staticmethod
    def _generate_listing(args: dict[str, Any]) -> ToolGatewayResult:
        product_id = str(args["product_id"])
        style = str(args.get("style") or "标准")
        current_content = str(args.get("current_content") or "").strip()
        target_length = args.get("target_length")

        seed = hashlib.sha256(
            json.dumps(args, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode("utf-8")
        ).hexdigest()[:10]
        base_title = current_content.splitlines()[0].strip() if current_content else f"商品 {product_id[:8]}"
        title = f"【{style}】{base_title}"[:60]
        selling_points = [
            f"围绕{style}风格突出核心卖点",
            "补充材质、规格与使用场景信息",
            "避免夸大或未经证实的承诺",
        ]
        description = (
            f"{title}。本建议基于输入参数与模板确定性生成（ref={seed}），"
            "仅用于文案优化参考，不写入商品实体。"
        )
        if isinstance(target_length, int) and target_length > 0:
            description = description[:target_length]
        return ToolGatewayResult(
            status="OK",
            data={
                "suggestions": [
                    {
                        "title": title,
                        "selling_points": selling_points,
                        "description": description,
                    }
                ],
                "persisted": False,
                "simulated": True,
            },
            message="listing suggestions generated (not persisted)",
        )

    async def _search_knowledge(
        self, name: str, args: dict[str, Any], ctx: NativeToolContext
    ) -> ToolGatewayResult:
        query = str(args["query"])
        top_k = int(args.get("top_k") or self.rag_default_top_k)
        doc_type = "POLICY" if name == "search_policy" else "SOP"
        try:
            if _accepts_doc_type(self.retriever):
                items = await self.retriever.search(
                    query, store_id=ctx.store_id, top_k=top_k, doc_type=doc_type
                )
            else:
                items = await self.retriever.search(query, store_id=ctx.store_id, top_k=top_k)
        except Exception:
            return ToolGatewayResult(
                status="FAILED",
                error_code=ErrorCode.TOOL_FAILED.value,
                message="knowledge retrieval failed",
            )
        if not items:
            return ToolGatewayResult(
                status="OK",
                data={
                    "items": [],
                    "source": "RAG",
                    "query": query,
                    "doc_type": doc_type,
                    "no_answer": True,
                },
                message="no reliable knowledge evidence found",
            )
        safe_items = []
        has_conflict = False
        for item in items:
            if item.get("conflict"):
                has_conflict = True
            safe_items.append(
                {
                    "chunk_id": item.get("chunk_id"),
                    "document_id": item.get("document_id"),
                    "document_version": item.get("document_version") or item.get("version"),
                    "version": item.get("version") or item.get("document_version"),
                    "chunk_no": item.get("chunk_no"),
                    "title": item.get("title"),
                    "doc_type": item.get("doc_type") or doc_type,
                    "content": item.get("content", ""),
                    "score": item.get("score", 0),
                    "rerank_score": item.get("rerank_score"),
                    "source": item.get("source"),
                    "scope_key": item.get("scope_key"),
                }
            )
        data = {
            "items": safe_items,
            "source": "RAG",
            "query": query,
            "doc_type": doc_type,
            "no_answer": False,
        }
        if has_conflict:
            data["conflict"] = True
        return ToolGatewayResult(
            status="OK",
            data=data,
            message="knowledge snippets retrieved",
        )
