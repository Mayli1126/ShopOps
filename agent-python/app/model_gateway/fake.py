"""Deterministic Fake Model Provider for tests and CI (IMP §7.7/§15.2)."""
from __future__ import annotations

import asyncio
import hashlib
import inspect
import json
from collections.abc import Awaitable, Callable, Sequence
from typing import Any

from app.model_gateway.contracts import (
    FakeTurn,
    ModelRequest,
    ProviderCompletion,
    TokenUsage,
)
from app.model_gateway.errors import ModelFailedError, ModelTimeoutError

FakeScript = Sequence[FakeTurn] | Callable[[ModelRequest], FakeTurn | Awaitable[FakeTurn]]


def _request_digest(request: ModelRequest) -> str:
    canonical = json.dumps(
        request.model_dump(mode="json"),
        ensure_ascii=False,
        sort_keys=True,
        separators=(",", ":"),
    )
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


class FakeModelProvider:
    name = "fake"

    def __init__(
        self,
        *,
        model_name: str = "fake-model",
        script: FakeScript | None = None,
    ) -> None:
        self._model_name = model_name
        self._script = script
        self._index = 0
        self._lock = asyncio.Lock()

    @property
    def model_name(self) -> str:
        return self._model_name

    async def _next_turn(self, request: ModelRequest) -> FakeTurn | None:
        if self._script is None:
            return None
        if callable(self._script):
            result = self._script(request)
            if inspect.isawaitable(result):
                return await result
            return result
        async with self._lock:
            if self._index < len(self._script):
                turn = self._script[self._index]
                self._index += 1
                return turn
        return None

    async def generate(self, request: ModelRequest) -> ProviderCompletion:
        turn = await self._next_turn(request)
        digest = _request_digest(request)
        request_id = f"fake-{digest[:16]}"
        estimated_input = max(1, sum(len(message.content) for message in request.messages) // 4)
        estimated_output = max(1, len((turn.content if turn else "fake response")) // 4)

        if turn is None:
            return ProviderCompletion(
                provider=self.name,
                model=self._model_name,
                content=f"fake response [{digest[:12]}]",
                finish_reason="stop",
                usage=TokenUsage(input_tokens=estimated_input, output_tokens=estimated_output),
                latency_ms=0,
                request_id=request_id,
            )

        if turn.kind == "timeout":
            raise ModelTimeoutError("fake model timeout")
        if turn.kind == "provider_error":
            raise ModelFailedError("fake model provider error")

        content = turn.content
        finish_reason = "stop"
        if turn.kind == "structured":
            content = json.dumps(turn.structured_output, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
        elif turn.kind == "tool_calls":
            content = turn.content
            finish_reason = "tool_calls"
        elif turn.kind == "format_error":
            content = "{not-valid-json"

        return ProviderCompletion(
            provider=self.name,
            model=self._model_name,
            content=content,
            tool_calls=list(turn.tool_calls),
            finish_reason=finish_reason,  # type: ignore[arg-type]
            usage=TokenUsage(
                input_tokens=turn.input_tokens if turn.input_tokens is not None else estimated_input,
                output_tokens=turn.output_tokens if turn.output_tokens is not None else estimated_output,
                cost_microcents=turn.cost_microcents if turn.cost_microcents is not None else 0,
            ),
            latency_ms=turn.simulated_latency_ms,
            request_id=request_id,
        )
