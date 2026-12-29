from __future__ import annotations

import asyncio
import json
from decimal import Decimal

import httpx
import pytest

from app.model_gateway.contracts import ChatMessage, ModelRequest
from app.model_gateway.factory import create_model_provider
from app.model_gateway.gateway import ModelGateway
from app.model_gateway.openai_compatible import OpenAICompatibleProvider
from app.model_gateway.pricing import (
    PricingTable,
    calculate_cost_microcents,
    extract_cached_input_tokens,
    extract_explicit_cost_microcents,
)
from tests.conftest import build_settings


def _request() -> ModelRequest:
    return ModelRequest(messages=[ChatMessage(role="user", content="你好")])


def _completion(
    *,
    model: str = "qwen3.8-flash",
    usage: dict | None = None,
    include_usage: bool = True,
    document_cost: float | int | None = None,
) -> dict:
    body: dict = {
        "id": "chatcmpl-pricing-1",
        "model": model,
        "choices": [{"index": 0, "message": {"role": "assistant", "content": "ok"}, "finish_reason": "stop"}],
    }
    if include_usage:
        body["usage"] = usage if usage is not None else {"prompt_tokens": 1000, "completion_tokens": 500}
    if document_cost is not None:
        body["cost_microcents"] = document_cost
    return body


def _provider(handler, *, model_name: str = "qwen3.8-flash", **kwargs) -> tuple[OpenAICompatibleProvider, httpx.AsyncClient]:
    client = httpx.AsyncClient(base_url="http://model.test/v1", transport=httpx.MockTransport(handler))
    provider = OpenAICompatibleProvider(
        base_url="http://model.test/v1",
        api_key="unit-test-key",
        model_name=model_name,
        fallback_model_name=None,
        timeout_seconds=5,
        max_retries=0,
        client=client,
        **kwargs,
    )
    return provider, client


def test_default_pricing_qwen_and_deepseek_normal_usage() -> None:
    assert calculate_cost_microcents("qwen3.8-flash", 1_000_000, 1_000_000) == 3_500_000
    assert calculate_cost_microcents("deepseek-v4.1-flash-1214", 1_000_000, 1_000_000) == 5_000_000
    assert calculate_cost_microcents("qwen3.8-flash", 1_000, 500) == 2_150
    assert calculate_cost_microcents("deepseek-v4.1-flash-1214", 2_000, 1_000) == 6_000


@pytest.mark.parametrize(
    ("model", "usage", "expected_tokens", "expected_cost"),
    [
        ("qwen3.8-flash", {"prompt_tokens": 1_000_000, "completion_tokens": 1_000_000}, 400_000, 3_220_000),
        (
            "deepseek-v4.1-flash-1214",
            {"prompt_tokens": 1_000_000, "completion_tokens": 500_000},
            250_000,
            2_755_000,
        ),
    ],
)
def test_cached_input_split_uses_cache_price(
    model: str, usage: dict, expected_tokens: int, expected_cost: int
) -> None:
    assert extract_cached_input_tokens({"cached_tokens": expected_tokens}) == expected_tokens
    assert calculate_cost_microcents(model, usage["prompt_tokens"], usage["completion_tokens"], expected_tokens) == expected_cost


@pytest.mark.asyncio
async def test_provider_parses_cached_tokens_variants_and_equivalent_fields() -> None:
    variants = [
        {"prompt_tokens": 1_000_000, "completion_tokens": 1_000_000, "prompt_tokens_details": {"cached_tokens": 400_000}},
        {"prompt_tokens": 1_000_000, "completion_tokens": 1_000_000, "input_tokens_details": {"cached_tokens": 400_000}},
        {"prompt_tokens": 1_000_000, "completion_tokens": 1_000_000, "cached_tokens": 400_000},
        {"prompt_tokens": 1_000_000, "completion_tokens": 1_000_000, "prompt_cache_hit_tokens": 400_000},
    ]

    def handler(request: httpx.Request) -> httpx.Response:
        index = int(json.loads(request.content)["messages"][0]["content"])
        return httpx.Response(200, json=_completion(usage=variants[index]))

    provider, client = _provider(handler)
    try:
        for index in range(len(variants)):
            request = ModelRequest(messages=[ChatMessage(role="user", content=str(index))])
            completion = await provider.generate(request)
            assert completion.usage.input_tokens == 1_000_000
            assert completion.usage.output_tokens == 1_000_000
            assert completion.usage.cost_microcents == 3_220_000
    finally:
        await client.aclose()


@pytest.mark.asyncio
async def test_unknown_model_zero_and_explicit_upstream_cost_priority() -> None:
    cases = [
        # Unknown model without explicit cost -> zero.
        ("unknown-model", {"prompt_tokens": 1000, "completion_tokens": 500}, None, 0),
        # Unknown model with explicit usage cost -> upstream value wins.
        ("unknown-model", {"prompt_tokens": 1000, "completion_tokens": 500, "cost_microcents": 12345}, None, 12345),
        # Known model explicit cost wins over pricing table.
        ("qwen3.8-flash", {"prompt_tokens": 1000, "completion_tokens": 500, "cost_microcents": 7}, None, 7),
        # Explicit zero is still an upstream-provided cost.
        ("qwen3.8-flash", {"prompt_tokens": 1000, "completion_tokens": 500, "cost_microcents": 0}, None, 0),
        # Top-level document cost_microcents remains supported as fallback.
        ("qwen3.8-flash", {"prompt_tokens": 1000, "completion_tokens": 500}, 999, 999),
    ]

    current = {"case": 0}

    def handler(request: httpx.Request) -> httpx.Response:
        model, usage, doc_cost, _expected = cases[current["case"]]
        current["case"] += 1
        return httpx.Response(200, json=_completion(model=model, usage=usage, document_cost=doc_cost))

    provider, client = _provider(handler)
    try:
        for _model, _usage, _doc_cost, expected in cases:
            completion = await provider.generate(_request())
            assert completion.usage.cost_microcents == expected
    finally:
        await client.aclose()


@pytest.mark.asyncio
async def test_actual_response_model_is_recorded_and_used_for_pricing() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        assert json.loads(request.content)["model"] == "configured-alias"
        return httpx.Response(
            200,
            json=_completion(
                model="qwen3.8-flash",
                usage={"prompt_tokens": 1_000_000, "completion_tokens": 1_000_000},
            ),
        )

    provider, client = _provider(handler, model_name="configured-alias")
    try:
        gateway = ModelGateway(provider)
        response = await gateway.complete(_request())
        assert response.metadata.model == "qwen3.8-flash"
        assert response.metadata.cost_microcents == 3_500_000
    finally:
        await client.aclose()


def test_rounding_half_up_boundaries() -> None:
    # 1 input token @0.8 = 0.8 -> 1; 0.4 -> 0; 0.5 -> 1.
    assert calculate_cost_microcents("qwen3.8-flash", 1, 0) == 1
    assert calculate_cost_microcents("qwen3.8-flash", 4, 0, 4) == 0
    assert calculate_cost_microcents("qwen3.8-flash", 5, 0, 5) == 1
    assert calculate_cost_microcents("deepseek-v4.1-flash-1214", 24, 0, 24) == 0
    assert calculate_cost_microcents("deepseek-v4.1-flash-1214", 25, 0, 25) == 1
    # Output 1 token @2.7 -> 3; @4 -> 4.
    assert calculate_cost_microcents("qwen3.8-flash", 0, 1) == 3
    assert calculate_cost_microcents("deepseek-v4.1-flash-1214", 0, 1) == 4
    # Upstream explicit fractional microcents also uses half-up rounding.
    assert extract_explicit_cost_microcents({"cost_microcents": Decimal("0.5")}) == 1
    assert extract_explicit_cost_microcents({"cost_microcents": 0.49}) == 0


@pytest.mark.asyncio
async def test_missing_or_malformed_usage_never_crashes() -> None:
    responses = [
        _completion(include_usage=False),
        _completion(usage={}),
        _completion(usage={"prompt_tokens": "bad", "completion_tokens": None, "cost_microcents": "oops"}),
        _completion(
            usage={
                "prompt_tokens": -10,
                "completion_tokens": -5,
                "cost_microcents": -100,
                "cached_tokens": {"bad": 1},
            }
        ),
        _completion(
            usage={
                "prompt_tokens": 100,
                "completion_tokens": 10,
                "cached_tokens": 999,
                "prompt_tokens_details": "not-a-dict",
            }
        ),
        _completion(
            usage={
                "prompt_tokens": "100",
                "completion_tokens": "10",
                "cached_tokens": "20",
                "cost_microcents": "not-a-number",
            }
        ),
    ]
    expected = [(0, 0), (0, 0), (0, 0), (0, 0), (100, 37), (100, 93)]
    index = {"value": 0}

    def handler(request: httpx.Request) -> httpx.Response:
        payload = responses[index["value"]]
        index["value"] += 1
        return httpx.Response(200, json=payload)

    provider, client = _provider(handler)
    try:
        for _ in responses:
            completion = await provider.generate(_request())
            assert completion.content == "ok"
            expected_input, expected_cost = expected[index["value"] - 1]
            assert completion.usage.input_tokens == expected_input
            assert completion.usage.cost_microcents == expected_cost
    finally:
        await client.aclose()


def test_pricing_override_json_case_whitespace_and_invalid_fallback(caplog) -> None:
    raw = json.dumps(
        {
            "  QWEN3.8-FLASH  ": {
                "input_per_million_tokens": "2",
                "cached_input": 0.5,
                "output": 4,
            },
            "  ": {"input": 1, "output": 1},
            "broken-model": {"input": "bad", "output": 1},
        }
    )
    table = PricingTable.from_json(raw)
    assert calculate_cost_microcents("qwen3.8-flash", 1_000_000, 1_000_000, pricing=table) == 6_000_000
    assert calculate_cost_microcents(" qwen3.8-flash ", 1_000_000, 0, 1_000_000, pricing=table) == 500_000
    assert calculate_cost_microcents("deepseek-v4.1-flash-1214", 1_000_000, 1_000_000, pricing=table) == 5_000_000
    assert calculate_cost_microcents("broken-model", 1_000_000, 1_000_000, pricing=table) == 0

    nested = PricingTable.from_json(
        {"models": {" DEEPSEEK-V4.1-FLASH-1214 ": {"input": 3, "cached_input": 1, "output": 6}}}
    )
    assert calculate_cost_microcents("deepseek-v4.1-flash-1214", 1_000_000, 1_000_000, pricing=nested) == 9_000_000

    fallback = PricingTable.from_json("{not valid json")
    assert calculate_cost_microcents("qwen3.8-flash", 1_000_000, 1_000_000, pricing=fallback) == 3_500_000
    assert "ignoring invalid MODEL_PRICING_JSON" in caplog.text


@pytest.mark.asyncio
async def test_provider_override_and_factory_forwarding(tmp_path) -> None:
    pricing_json = json.dumps(
        {"qwen3.8-flash": {"input": 2, "cached_input": 0.5, "output": 4}},
    )

    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json=_completion(
                model="qwen3.8-flash",
                usage={"prompt_tokens": 1_000_000, "completion_tokens": 1_000_000, "cached_tokens": 1_000_000},
            ),
        )

    settings = build_settings(
        tmp_path,
        model_provider="openai_compatible",
        model_base_url="http://model.test/v1",
        model_api_key="unit-test-key",
        model_name="qwen3.8-flash",
        model_pricing_json=pricing_json,
    )
    provider = create_model_provider(settings)
    assert isinstance(provider, OpenAICompatibleProvider)
    client = httpx.AsyncClient(base_url="http://model.test/v1", transport=httpx.MockTransport(handler))
    provider._client = client  # inject deterministic transport for unit test
    try:
        completion = await provider.generate(_request())
        assert completion.usage.cost_microcents == 4_500_000
    finally:
        await provider.close()


def test_model_pricing_json_environment_override(tmp_path, monkeypatch) -> None:
    monkeypatch.setenv(
        "MODEL_PRICING_JSON",
        json.dumps({"qwen3.8-flash": {"input": 0.5, "cached_input": 0.1, "output": 1.5}}),
    )
    settings = build_settings(tmp_path)
    assert settings.model_pricing_json is not None
    provider = OpenAICompatibleProvider(
        base_url="http://model.test/v1",
        api_key="unit-test-key",
        model_name="qwen3.8-flash",
        model_pricing_json=settings.model_pricing_json,
    )
    assert calculate_cost_microcents(
        "qwen3.8-flash", 1_000_000, 1_000_000, pricing=provider._pricing
    ) == 2_000_000


@pytest.mark.asyncio
async def test_concurrent_usage_accounting_is_independent() -> None:
    async def handler(request: httpx.Request) -> httpx.Response:
        content = json.loads(request.content)["messages"][0]["content"]
        model, input_tokens, output_tokens, cached = content.split(",")
        return httpx.Response(
            200,
            json=_completion(
                model=model,
                usage={
                    "prompt_tokens": int(input_tokens),
                    "completion_tokens": int(output_tokens),
                    "prompt_tokens_details": {"cached_tokens": int(cached)},
                },
            ),
        )

    provider, client = _provider(handler)
    try:
        requests = [
            ModelRequest(messages=[ChatMessage(role="user", content="qwen3.8-flash,1000000,1000000,400000")]),
            ModelRequest(messages=[ChatMessage(role="user", content="deepseek-v4.1-flash-1214,1000000,500000,250000")]),
            ModelRequest(messages=[ChatMessage(role="user", content="unknown-model,1000,1000,0")]),
        ] * 8
        results = await asyncio.gather(*(provider.generate(request) for request in requests))
        costs = [result.usage.cost_microcents for result in results]
        assert costs == [3_220_000, 2_755_000, 0] * 8
    finally:
        await client.aclose()
