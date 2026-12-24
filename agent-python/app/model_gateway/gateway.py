"""Thin Model Gateway skeleton: structured validation and call metadata."""
from __future__ import annotations

import inspect
import json
import logging
from collections.abc import Callable
from typing import Any

import jsonschema

from app.model_gateway.contracts import (
    ModelCallMetadata,
    ModelProvider,
    ModelRequest,
    ModelResponse,
)
from app.model_gateway.errors import (
    ModelCallError,
    ModelFailedError,
    ModelFormatError,
)
from app.observability.logging import log_event

logger = logging.getLogger("shopops.model")

CallRecorder = Callable[[ModelCallMetadata], Any]


class ModelGateway:
    def __init__(self, provider: ModelProvider, recorder: CallRecorder | None = None) -> None:
        self.provider = provider
        self.recorder = recorder

    async def _record(self, metadata: ModelCallMetadata) -> None:
        if self.recorder is not None:
            result = self.recorder(metadata)
            if inspect.isawaitable(result):
                await result

    def _log(self, metadata: ModelCallMetadata) -> None:
        log_event(
            logger,
            logging.INFO if metadata.status == "OK" else logging.WARNING,
            "model.call",
            "model call completed" if metadata.status == "OK" else "model call failed",
            status=metadata.status,
            error_type=metadata.error_code,
            duration_ms=metadata.latency_ms,
            provider=metadata.provider,
            model=metadata.model,
            purpose=metadata.purpose,
            step_no=metadata.step_no,
            prompt_version=metadata.prompt_version,
            input_tokens=metadata.input_tokens,
            output_tokens=metadata.output_tokens,
            cost_microcents=metadata.cost_microcents,
        )

    async def _fail(
        self,
        request: ModelRequest,
        error: ModelCallError,
        *,
        provider: str,
        model: str,
    ) -> ModelCallError:
        metadata = ModelCallMetadata(
            provider=provider,
            model=model,
            purpose=request.purpose,
            step_no=request.step_no,
            prompt_version=request.prompt_version,
            request_id=None,
            status="FAILED",
            error_code=error.code.value,
        )
        error.metadata = metadata
        self._log(metadata)
        await self._record(metadata)
        return error

    async def complete(self, request: ModelRequest) -> ModelResponse:
        provider_name = getattr(self.provider, "name", "unknown")
        model_name = getattr(self.provider, "model_name", None) or "unknown"
        try:
            completion = await self.provider.generate(request)
        except ModelCallError as exc:
            raise await self._fail(request, exc, provider=provider_name, model=model_name) from exc
        except Exception as exc:
            error = ModelFailedError("provider raised an unexpected error")
            raise await self._fail(request, error, provider=provider_name, model=model_name) from exc

        structured_output: Any | None = None
        if request.response_schema is not None:
            try:
                structured_output = json.loads(completion.content)
                jsonschema.validate(instance=structured_output, schema=request.response_schema)
            except (json.JSONDecodeError, jsonschema.ValidationError, TypeError, ValueError) as exc:
                error = ModelFormatError("model output did not match response_schema")
                error.metadata = ModelCallMetadata(
                    provider=completion.provider,
                    model=completion.model,
                    purpose=request.purpose,
                    step_no=request.step_no,
                    prompt_version=request.prompt_version,
                    request_id=completion.request_id,
                    input_tokens=completion.usage.input_tokens,
                    output_tokens=completion.usage.output_tokens,
                    cost_microcents=completion.usage.cost_microcents,
                    latency_ms=completion.latency_ms,
                    status="FAILED",
                    error_code=error.code.value,
                )
                self._log(error.metadata)
                await self._record(error.metadata)
                raise error from exc

        metadata = ModelCallMetadata(
            provider=completion.provider,
            model=completion.model,
            purpose=request.purpose,
            step_no=request.step_no,
            prompt_version=request.prompt_version,
            request_id=completion.request_id,
            input_tokens=completion.usage.input_tokens,
            output_tokens=completion.usage.output_tokens,
            cost_microcents=completion.usage.cost_microcents,
            latency_ms=completion.latency_ms,
            status="OK",
            error_code=None,
        )
        self._log(metadata)
        await self._record(metadata)
        return ModelResponse(
            content=completion.content,
            structured_output=structured_output,
            tool_calls=list(completion.tool_calls),
            finish_reason=completion.finish_reason,
            metadata=metadata,
        )
