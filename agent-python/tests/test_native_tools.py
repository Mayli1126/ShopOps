from __future__ import annotations

from dataclasses import fields

import pytest

from app.tools.native import NativeToolContext, NativeToolExecutor, PendingRagRetriever


def _ctx() -> NativeToolContext:
    return NativeToolContext(
        run_id="run-1",
        store_id="store-1",
        user_id="user-1",
        trace_id="trace-1",
        step_no=0,
    )


@pytest.mark.asyncio
async def test_generate_listing_is_deterministic_and_not_persisted() -> None:
    executor = NativeToolExecutor()
    args = {
        "product_id": "11111111-1111-7111-8111-111111111111",
        "style": "简洁",
        "target_length": 300,
        "current_content": "保温杯 500ml",
    }
    first = await executor.execute("generate_listing", args, _ctx())
    second = await executor.execute("generate_listing", args, _ctx())
    assert first.status == "OK"
    assert first.data == second.data
    assert first.data["persisted"] is False
    assert first.data["simulated"] is True
    suggestion = first.data["suggestions"][0]
    assert "简洁" in suggestion["title"]
    assert len(suggestion["description"]) <= 300
    assert "不写入商品实体" in suggestion["description"]
    truncated = await executor.execute(
        "generate_listing",
        {**args, "target_length": 20},
        _ctx(),
    )
    assert len(truncated.data["suggestions"][0]["description"]) == 20


@pytest.mark.asyncio
async def test_search_policy_and_sop_return_explicit_no_answer_without_fabrication() -> None:
    executor = NativeToolExecutor()
    for name, expected_doc_type in (("search_policy", "POLICY"), ("search_sop", "SOP")):
        result = await executor.execute(name, {"query": "退款规则", "top_k": 3}, _ctx())
        assert result.status == "OK"
        assert result.data["items"] == []
        assert result.data["no_answer"] is True
        assert result.data["doc_type"] == expected_doc_type
        assert "no reliable" in result.message


@pytest.mark.asyncio
async def test_search_uses_rag_abstraction_and_sanitizes_items() -> None:
    class FakeRetriever:
        async def search(self, query: str, *, store_id: str, top_k: int):
            assert query == "发货时效"
            assert store_id == "store-1"
            assert top_k == 2
            return [
                {
                    "document_id": "doc-1",
                    "version": "v1",
                    "chunk_id": "chunk-1",
                    "content": "政策片段",
                    "score": 0.9,
                    "scope_key": "store-1",
                    "secret": "must-not-leak",
                }
            ]

    executor = NativeToolExecutor(FakeRetriever())
    result = await executor.execute("search_policy", {"query": "发货时效", "top_k": 2}, _ctx())
    assert result.status == "OK"
    assert result.data["no_answer"] is False
    item = result.data["items"][0]
    assert item["chunk_id"] == "chunk-1"
    assert item["document_version"] == "v1"
    assert item["version"] == "v1"
    assert "secret" not in item


@pytest.mark.asyncio
async def test_native_executor_has_no_database_dependency_and_unknown_tool_fails() -> None:
    names = {field.name for field in fields(NativeToolContext)}
    assert not any("session" in name or "db" in name for name in names)
    executor = NativeToolExecutor()
    unknown = await executor.execute("does_not_exist", {}, _ctx())
    assert unknown.status == "FAILED"
    assert unknown.error_code == "TOOL_NOT_FOUND"


@pytest.mark.asyncio
async def test_pending_rag_retriever_returns_empty() -> None:
    assert await PendingRagRetriever().search("anything", store_id="s", top_k=5) == []
