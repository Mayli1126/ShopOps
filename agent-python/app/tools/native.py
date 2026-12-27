"""AGENT_NATIVE read/compute handler framework (no business DB access)."""
from __future__ import annotations

import hashlib
import json
from dataclasses import dataclass
from typing import Any, Protocol

from app.core.errors import ErrorCode
from app.tools.contracts import ToolGatewayResult


class KnowledgeRetriever(Protocol):
    async def search(self, query: str, *, store_id: str, top_k: int) -> list[dict[str, Any]]: ...


class PendingRagRetriever:
    """T23 not yet implemented: explicitly returns no knowledge chunks."""

    async def search(self, query: str, *, store_id: str, top_k: int) -> list[dict[str, Any]]:
        return []


@dataclass(frozen=True)
class NativeToolContext:
    run_id: str
    store_id: str
    user_id: str
    trace_id: str
    step_no: int
    agent_name: str | None = None


class NativeToolExecutor:
    """Deterministic local read-only/compute tools.

    Intentionally receives no SQLAlchemy session or database engine: native tools
    cannot write business data. Only the Tool Gateway persists redacted tool traces.
    """

    def __init__(self, retriever: KnowledgeRetriever | None = None, *, rag_default_top_k: int = 8) -> None:
        self.retriever: KnowledgeRetriever = retriever or PendingRagRetriever()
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
        try:
            items = await self.retriever.search(query, store_id=ctx.store_id, top_k=top_k)
        except Exception:
            return ToolGatewayResult(
                status="FAILED",
                error_code=ErrorCode.TOOL_FAILED.value,
                message="knowledge retrieval failed",
            )
        if not items:
            # Never fabricate policy/SOP content before T23.
            return ToolGatewayResult(
                status="OK",
                data={
                    "items": [],
                    "source": "RAG",
                    "pending_task": "T23",
                    "query": query,
                    "doc_type": "POLICY" if name == "search_policy" else "SOP",
                },
                message="knowledge retrieval is pending T23; no policy content fabricated",
            )
        safe_items = [
            {
                "document_id": item.get("document_id"),
                "version": item.get("version"),
                "chunk_id": item.get("chunk_id"),
                "content": item.get("content", ""),
                "score": item.get("score", 0),
                "scope_key": item.get("scope_key"),
            }
            for item in items
        ]
        return ToolGatewayResult(
            status="OK",
            data={"items": safe_items, "source": "RAG", "query": query},
            message="knowledge snippets retrieved",
        )
