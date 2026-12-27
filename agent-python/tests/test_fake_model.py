from __future__ import annotations

from pathlib import Path

import pytest

from app.core.error_codes import ErrorCode
from app.model_gateway.contracts import (
    ChatMessage,
    FakeTurn,
    ModelCallMetadata,
    ModelRequest,
    ToolCallRequest,
    ToolDefinition,
)
from app.model_gateway.errors import ModelFailedError, ModelFormatError, ModelTimeoutError
from app.model_gateway.factory import create_model_provider
from app.model_gateway.fake import FakeModelProvider
from app.model_gateway.openai_compatible import OpenAICompatibleProvider
from app.model_gateway.gateway import ModelGateway
from tests.conftest import build_settings


def _request(**overrides) -> ModelRequest:
    values = {
        "run_id": "run-1",
        "step_no": 1,
        "purpose": "agent",
        "prompt_version": "v1",
        "messages": [ChatMessage(role="user", content="hello")],
        "tools": [
            ToolDefinition(
                name="list_low_stock_products",
                description="list",
                parameters={"type": "object", "properties": {}},
            )
        ],
    }
    values.update(overrides)
    return ModelRequest(**values)


@pytest.mark.asyncio
async def test_fake_default_response_is_deterministic_and_metadata_is_recorded() -> None:
    recorded: list[ModelCallMetadata] = []
    provider = FakeModelProvider()
    gateway = ModelGateway(provider, recorder=recorded.append)
    request = _request()

    first = await gateway.complete(request)
    second = await gateway.complete(request)

    assert first.content == second.content
    assert first.metadata.request_id == second.metadata.request_id
    assert first.metadata.provider == "fake"
    assert first.metadata.model == "fake-model"
    assert first.metadata.purpose == "agent"
    assert first.metadata.step_no == 1
    assert first.metadata.prompt_version == "v1"
    assert first.metadata.status == "OK"
    assert first.metadata.error_code is None
    assert first.metadata.input_tokens > 0
    assert len(recorded) == 2


@pytest.mark.asyncio
async def test_fake_structured_output_validates_and_returns_parsed_value() -> None:
    schema = {
        "type": "object",
        "properties": {"answer": {"type": "string"}},
        "required": ["answer"],
        "additionalProperties": False,
    }
    provider = FakeModelProvider(script=[FakeTurn(kind="structured", structured_output={"answer": "ok"})])
    gateway = ModelGateway(provider)
    response = await gateway.complete(_request(response_schema=schema))
    assert response.structured_output == {"answer": "ok"}
    assert response.finish_reason == "stop"


@pytest.mark.asyncio
async def test_fake_tool_call_request() -> None:
    turn = FakeTurn(
        kind="tool_calls",
        tool_calls=[
            ToolCallRequest(
                call_id="call-1",
                name="list_low_stock_products",
                arguments={"threshold": 10},
            )
        ],
    )
    gateway = ModelGateway(FakeModelProvider(script=[turn]))
    response = await gateway.complete(_request())
    assert response.finish_reason == "tool_calls"
    assert len(response.tool_calls) == 1
    assert response.tool_calls[0].name == "list_low_stock_products"
    assert response.tool_calls[0].arguments == {"threshold": 10}


@pytest.mark.asyncio
async def test_fake_timeout_and_provider_error_modes() -> None:
    timeout_gateway = ModelGateway(FakeModelProvider(script=[FakeTurn(kind="timeout")]))
    with pytest.raises(ModelTimeoutError) as timeout_exc:
        await timeout_gateway.complete(_request())
    assert timeout_exc.value.code == ErrorCode.MODEL_TIMEOUT
    assert timeout_exc.value.metadata is not None
    assert timeout_exc.value.metadata.status == "FAILED"
    assert timeout_exc.value.metadata.error_code == "MODEL_TIMEOUT"

    failed_gateway = ModelGateway(FakeModelProvider(script=[FakeTurn(kind="provider_error")]))
    with pytest.raises(ModelFailedError) as failed_exc:
        await failed_gateway.complete(_request())
    assert failed_exc.value.code == ErrorCode.MODEL_FAILED
    assert failed_exc.value.metadata.error_code == "MODEL_FAILED"


@pytest.mark.asyncio
async def test_fake_format_error_modes() -> None:
    schema = {
        "type": "object",
        "properties": {"answer": {"type": "string"}},
        "required": ["answer"],
    }
    malformed = ModelGateway(FakeModelProvider(script=[FakeTurn(kind="format_error")]))
    with pytest.raises(ModelFormatError) as malformed_exc:
        await malformed.complete(_request(response_schema=schema))
    assert malformed_exc.value.code == ErrorCode.MODEL_FORMAT
    assert malformed_exc.value.metadata is not None
    assert malformed_exc.value.metadata.error_code == "MODEL_FORMAT"

    wrong_schema = ModelGateway(
        FakeModelProvider(script=[FakeTurn(kind="structured", structured_output={"answer": 123})])
    )
    with pytest.raises(ModelFormatError) as schema_exc:
        await wrong_schema.complete(_request(response_schema=schema))
    assert schema_exc.value.metadata.error_code == "MODEL_FORMAT"


def test_provider_factory_switches_and_real_provider_is_not_silently_faked(tmp_path: Path) -> None:
    fake_settings = build_settings(tmp_path, model_provider="fake")
    assert isinstance(create_model_provider(fake_settings), FakeModelProvider)

    real_settings = build_settings(
        tmp_path,
        model_provider="openai_compatible",
        model_base_url="https://model.example.test/v1",
        model_api_key="test-model-key",
        model_name="example-model",
    )
    provider = create_model_provider(real_settings)
    assert isinstance(provider, OpenAICompatibleProvider)
    assert provider.model_name == "example-model"
