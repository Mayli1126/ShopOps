from __future__ import annotations

import json

import httpx
import pytest

from app.model_gateway.contracts import (
    ChatMessage,
    ModelRequest,
    ToolCallRequest,
    ToolDefinition,
)
from app.model_gateway.errors import ModelFailedError, ModelFormatError, ModelTimeoutError
from app.model_gateway.gateway import ModelGateway
from app.model_gateway.openai_compatible import OpenAICompatibleProvider


def _request(**overrides) -> ModelRequest:
    values = {
        "run_id": "run-1",
        "step_no": 2,
        "purpose": "agent",
        "prompt_version": "v1",
        "messages": [ChatMessage(role="user", content="你好")],
        "tools": [
            ToolDefinition(
                name="get_product",
                description="查询商品",
                parameters={"type": "object", "properties": {"product_id": {"type": "string"}}},
            )
        ],
    }
    values.update(overrides)
    return ModelRequest(**values)


def _provider(handler, **overrides) -> tuple[OpenAICompatibleProvider, httpx.AsyncClient]:
    client = httpx.AsyncClient(
        base_url="http://model.test/v1",
        transport=httpx.MockTransport(handler),
    )
    provider = OpenAICompatibleProvider(
        base_url="http://model.test/v1",
        api_key="super-secret-model-key",
        model_name="primary-model",
        fallback_model_name=overrides.pop("fallback_model_name", "fallback-model"),
        timeout_seconds=5,
        max_retries=overrides.pop("max_retries", 1),
        client=client,
    )
    return provider, client


def _completion(content: str = "hello", *, model: str = "primary-model", usage: dict | None = None, tool_calls=None):
    message: dict = {"role": "assistant", "content": content}
    if tool_calls is not None:
        message["tool_calls"] = tool_calls
    return {
        "id": "chatcmpl-test-1",
        "model": model,
        "choices": [
            {
                "index": 0,
                "message": message,
                "finish_reason": "tool_calls" if tool_calls else "stop",
            }
        ],
        "usage": usage or {"prompt_tokens": 3, "completion_tokens": 2, "cost_microcents": 7},
    }


@pytest.mark.asyncio
async def test_openai_compatible_request_headers_body_tools_and_usage() -> None:
    captured: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        captured.append(request)
        return httpx.Response(200, json=_completion("hi", model="primary-model-2026"))

    provider, client = _provider(handler)
    try:
        completion = await provider.generate(_request())
        assert completion.provider == "openai_compatible"
        assert completion.model == "primary-model-2026"
        assert completion.content == "hi"
        assert completion.finish_reason == "stop"
        assert completion.usage.input_tokens == 3
        assert completion.usage.output_tokens == 2
        assert completion.usage.cost_microcents == 7
        assert completion.request_id
        request = captured[0]
        assert request.url.path == "/v1/chat/completions"
        assert request.headers["Authorization"] == "Bearer super-secret-model-key"
        body = json.loads(request.content)
        assert body["model"] == "primary-model"
        assert body["stream"] is False
        assert body["messages"] == [{"role": "user", "content": "你好"}]
        assert body["tools"] == [
            {
                "type": "function",
                "function": {
                    "name": "get_product",
                    "description": "查询商品",
                    "parameters": {"type": "object", "properties": {"product_id": {"type": "string"}}},
                },
            }
        ]
    finally:
        await client.aclose()


@pytest.mark.asyncio
async def test_openai_compatible_tool_call_parsing_and_response_format() -> None:
    captured: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        captured.append(request)
        return httpx.Response(
            200,
            json=_completion(
                "",
                tool_calls=[
                    {
                        "id": "call_abc",
                        "type": "function",
                        "function": {
                            "name": "generate_listing",
                            "arguments": json.dumps({"product_id": "p1"}),
                        },
                    }
                ],
            ),
        )

    provider, client = _provider(handler)
    schema = {"type": "object", "properties": {"ok": {"type": "boolean"}}}
    try:
        completion = await provider.generate(_request(response_schema=schema))
        assert completion.finish_reason == "tool_calls"
        assert completion.tool_calls == [
            ToolCallRequest(call_id="call_abc", name="generate_listing", arguments={"product_id": "p1"})
        ]
        body = json.loads(captured[0].content)
        assert body["response_format"] == {"type": "json_object"}
    finally:
        await client.aclose()


@pytest.mark.asyncio
async def test_openai_compatible_retries_500_then_timeout_failover() -> None:
    models: list[str] = []

    def retry_handler(request: httpx.Request) -> httpx.Response:
        models.append(json.loads(request.content)["model"])
        if len(models) == 1:
            return httpx.Response(500, json={"error": "upstream"})
        return httpx.Response(200, json=_completion("ok", model="primary-model"))

    provider, client = _provider(retry_handler, max_retries=1)
    try:
        completion = await provider.generate(_request())
        assert completion.content == "ok"
        assert models == ["primary-model", "primary-model"]
    finally:
        await client.aclose()

    models = []

    def timeout_handler(request: httpx.Request) -> httpx.Response:
        model = json.loads(request.content)["model"]
        models.append(model)
        if model == "primary-model":
            raise httpx.ReadTimeout("primary timed out", request=request)
        return httpx.Response(200, json=_completion("fallback ok", model=model))

    provider2, client2 = _provider(timeout_handler, max_retries=1)
    try:
        completion2 = await provider2.generate(_request())
        assert completion2.content == "fallback ok"
        assert completion2.model == "fallback-model"
        assert models == ["primary-model", "primary-model", "fallback-model"]
    finally:
        await client2.aclose()


@pytest.mark.asyncio
async def test_openai_compatible_permanent_401_no_retry_and_errors_do_not_leak_key() -> None:
    calls = 0

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal calls
        calls += 1
        return httpx.Response(401, json={"error": "bad key super-secret-model-key"})

    provider, client = _provider(handler, max_retries=2)
    try:
        with pytest.raises(ModelFailedError) as exc:
            await provider.generate(_request())
        assert calls == 1
        assert "super-secret-model-key" not in str(exc.value)
    finally:
        await client.aclose()

    timeout_models: list[str] = []

    def always_timeout(request: httpx.Request) -> httpx.Response:
        timeout_models.append(json.loads(request.content)["model"])
        raise httpx.ReadTimeout("timeout", request=request)

    provider2, client2 = _provider(always_timeout, max_retries=1)
    try:
        with pytest.raises(ModelTimeoutError) as timeout_exc:
            await provider2.generate(_request())
        assert timeout_exc.value.code.value == "MODEL_TIMEOUT"
        assert timeout_models == ["primary-model", "primary-model", "fallback-model", "fallback-model"]
    finally:
        await client2.aclose()


@pytest.mark.asyncio
async def test_gateway_json_format_repair_success_and_failure_records_usage() -> None:
    captured: list[dict] = []

    def repair_handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        captured.append(body)
        if len(captured) == 1:
            return httpx.Response(
                200,
                json=_completion(
                    "not-json",
                    usage={"prompt_tokens": 4, "completion_tokens": 2, "cost_microcents": 3},
                ),
            )
        assert body["model"] == "primary-model"
        assert "JSON Schema" in body["messages"][-1]["content"]
        return httpx.Response(
            200,
            json=_completion(
                '{"answer": "fixed"}',
                usage={"prompt_tokens": 5, "completion_tokens": 3, "cost_microcents": 4},
            ),
        )

    provider, client = _provider(repair_handler)
    schema = {
        "type": "object",
        "properties": {"answer": {"type": "string"}},
        "required": ["answer"],
        "additionalProperties": False,
    }
    try:
        gateway = ModelGateway(provider, format_repair_attempts=1)
        response = await gateway.complete(_request(response_schema=schema))
        assert response.structured_output == {"answer": "fixed"}
        assert len(captured) == 2
        assert response.metadata.status == "OK"
        assert response.metadata.input_tokens == 9
        assert response.metadata.output_tokens == 5
        assert response.metadata.cost_microcents == 7
    finally:
        await client.aclose()

    # Repair remains invalid -> MODEL_FORMAT with metadata; finite attempts enforced.
    attempts = 0

    def bad_handler(request: httpx.Request) -> httpx.Response:
        nonlocal attempts
        attempts += 1
        return httpx.Response(200, json=_completion('{"wrong": 1}'))

    provider2, client2 = _provider(bad_handler)
    try:
        gateway2 = ModelGateway(provider2, format_repair_attempts=1)
        with pytest.raises(ModelFormatError) as exc:
            await gateway2.complete(_request(response_schema=schema))
        assert exc.value.metadata is not None
        assert exc.value.metadata.error_code == "MODEL_FORMAT"
        assert attempts == 2
    finally:
        await client2.aclose()
