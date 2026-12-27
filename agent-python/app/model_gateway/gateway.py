"""Model Gateway: structured validation, limited JSON repair and call metadata."""
from __future__ import annotations

import inspect
import json
import logging
from collections.abc import Callable
from typing import Any

import jsonschema

from app.model_gateway.contracts import (
    ChatMessage,
    ModelCallMetadata,
    ModelProvider,
    ModelRequest,
    ModelResponse,
    ProviderCompletion,
)
from app.model_gateway.errors import (
    ModelCallError,
    ModelFailedError,
    ModelFormatError,
)
from app.observability.logging import log_event

logger = logging.getLogger("shopops.model")

CallRecorder = Callable[[ModelCallMetadata], Any]
DEFAULT_FORMAT_REPAIR_ATTEMPTS = 1


def _strip_json_fences(content: str) -> str:
    text = content.strip()
    if not text.startswith("```"):
        return text
    lines = text.splitlines()
    if lines and lines[0].strip().startswith("```"):
        lines = lines[1:]
    if lines and lines[-1].strip() == "```":
        lines = lines[:-1]
    return "\n".join(lines).strip()


def _parse_structured(content: str, schema: dict[str, Any]) -> Any:
    text = _strip_json_fences(content)
    parsed = json.loads(text)
    jsonschema.validate(instance=parsed, schema=schema)
    return parsed


class _UsageAccumulator:
    def __init__(self, provider: str, model: str, purpose: str, step_no: int, prompt_version: str | None) -> None:
        self.provider = provider
        self.model = model
        self.purpose = purpose
        self.step_no = step_no
        self.prompt_version = prompt_version
        self.request_id: str | None = None
        self.input_tokens = 0
        self.output_tokens = 0
        self.cost_microcents = 0
        self.latency_ms = 0

    def add(
        self,
        *,
        provider: str,
        model: str,
        request_id: str | None,
        input_tokens: int,
        output_tokens: int,
        cost_microcents: int,
        latency_ms: int,
    ) -> None:
        self.provider = provider or self.provider
        self.model = model or self.model
        self.request_id = request_id or self.request_id
        self.input_tokens += max(0, int(input_tokens or 0))
        self.output_tokens += max(0, int(output_tokens or 0))
        self.cost_microcents += max(0, int(cost_microcents or 0))
        self.latency_ms += max(0, int(latency_ms or 0))

    def metadata(self, *, status: str, error_code: str | None) -> ModelCallMetadata:
        return ModelCallMetadata(
            provider=self.provider,
            model=self.model,
            purpose=self.purpose,
            step_no=self.step_no,
            prompt_version=self.prompt_version,
            request_id=self.request_id,
            input_tokens=self.input_tokens,
            output_tokens=self.output_tokens,
            cost_microcents=self.cost_microcents,
            latency_ms=self.latency_ms,
            status=status,  # type: ignore[arg-type]
            error_code=error_code,
        )


class ModelGateway:
    def __init__(
        self,
        provider: ModelProvider,
        recorder: CallRecorder | None = None,
        *,
        format_repair_attempts: int = DEFAULT_FORMAT_REPAIR_ATTEMPTS,
    ) -> None:
        self.provider = provider
        self.recorder = recorder
        self.format_repair_attempts = max(0, int(format_repair_attempts))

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

    def _repair_request(self, request: ModelRequest, bad_content: str) -> ModelRequest:
        schema_text = json.dumps(request.response_schema or {}, ensure_ascii=False, sort_keys=True)
        repair_messages = list(request.messages) + [
            ChatMessage(role="assistant", content=(bad_content or "")[:4000]),
            ChatMessage(
                role="user",
                content=(
                    "上一次输出不是合法 JSON 或不符合约定 Schema。请仅返回符合以下 JSON Schema 的合法 JSON，"
                    "不要包含 Markdown 代码块或额外解释：\n"
                    + schema_text
                ),
            ),
        ]
        return request.model_copy(
            update={
                "messages": repair_messages,
                "response_schema": None,
                "tools": [],
            }
        )

    async def complete(self, request: ModelRequest) -> ModelResponse:
        provider_name = getattr(self.provider, "name", "unknown")
        model_name = getattr(self.provider, "model_name", None) or "unknown"
        try:
            completion: ProviderCompletion = await self.provider.generate(request)
        except ModelCallError as exc:
            raise await self._fail(request, exc, provider=provider_name, model=model_name) from exc
        except Exception as exc:
            error = ModelFailedError("provider raised an unexpected error")
            raise await self._fail(request, error, provider=provider_name, model=model_name) from exc

        usage = _UsageAccumulator(
            provider=completion.provider,
            model=completion.model,
            purpose=request.purpose,
            step_no=request.step_no,
            prompt_version=request.prompt_version,
        )
        usage.add(
            provider=completion.provider,
            model=completion.model,
            request_id=completion.request_id,
            input_tokens=completion.usage.input_tokens,
            output_tokens=completion.usage.output_tokens,
            cost_microcents=completion.usage.cost_microcents,
            latency_ms=completion.latency_ms,
        )

        structured_output: Any | None = None
        if request.response_schema is not None:
            repairs_left = self.format_repair_attempts
            while True:
                try:
                    structured_output = _parse_structured(completion.content, request.response_schema)
                    break
                except (json.JSONDecodeError, jsonschema.ValidationError, TypeError, ValueError) as exc:
                    if repairs_left > 0:
                        repairs_left -= 1
                        repair_request = self._repair_request(request, completion.content)
                        try:
                            completion = await self.provider.generate(repair_request)
                        except ModelCallError as repair_exc:
                            if repair_exc.metadata is not None:
                                usage.add(
                                    provider=repair_exc.metadata.provider,
                                    model=repair_exc.metadata.model,
                                    request_id=repair_exc.metadata.request_id,
                                    input_tokens=repair_exc.metadata.input_tokens,
                                    output_tokens=repair_exc.metadata.output_tokens,
                                    cost_microcents=repair_exc.metadata.cost_microcents,
                                    latency_ms=repair_exc.metadata.latency_ms,
                                )
                            error = ModelFormatError("model output repair failed")
                            error.metadata = usage.metadata(status="FAILED", error_code=error.code.value)
                            self._log(error.metadata)
                            await self._record(error.metadata)
                            raise error from repair_exc
                        except Exception as repair_exc:
                            error = ModelFormatError("model output repair failed")
                            error.metadata = usage.metadata(status="FAILED", error_code=error.code.value)
                            self._log(error.metadata)
                            await self._record(error.metadata)
                            raise error from repair_exc
                        usage.add(
                            provider=completion.provider,
                            model=completion.model,
                            request_id=completion.request_id,
                            input_tokens=completion.usage.input_tokens,
                            output_tokens=completion.usage.output_tokens,
                            cost_microcents=completion.usage.cost_microcents,
                            latency_ms=completion.latency_ms,
                        )
                        continue
                    error = ModelFormatError("model output did not match response_schema")
                    error.metadata = usage.metadata(status="FAILED", error_code=error.code.value)
                    self._log(error.metadata)
                    await self._record(error.metadata)
                    raise error from exc

        metadata = usage.metadata(status="OK", error_code=None)
        self._log(metadata)
        await self._record(metadata)
        return ModelResponse(
            content=completion.content,
            structured_output=structured_output,
            tool_calls=list(completion.tool_calls),
            finish_reason=completion.finish_reason,
            metadata=metadata,
        )
