"""OpenAI-compatible Chat Completions adapter with retry/failover (T22)."""
from __future__ import annotations

import json
import time
import uuid
from typing import Any

import httpx

from app.model_gateway.contracts import (
    ChatMessage,
    ModelProvider,
    ModelRequest,
    ProviderCompletion,
    TokenUsage,
    ToolCallRequest,
)
from app.model_gateway.errors import ModelFailedError, ModelFormatError, ModelTimeoutError
from app.model_gateway.pricing import (
    PricingTable,
    calculate_cost_microcents,
    extract_cached_input_tokens,
    extract_explicit_cost_microcents,
    parse_token_count,
)


def _message_payload(message: ChatMessage) -> dict[str, Any]:
    payload: dict[str, Any] = {"role": message.role, "content": message.content}
    if message.name:
        payload["name"] = message.name
    if message.tool_call_id:
        payload["tool_call_id"] = message.tool_call_id
    return payload


class OpenAICompatibleProvider:
    """Minimal OpenAI-compatible `/chat/completions` provider with primary/fallback failover."""

    name = "openai_compatible"

    def __init__(
        self,
        *,
        base_url: str,
        api_key: str,
        model_name: str,
        fallback_model_name: str | None = None,
        timeout_seconds: float = 60.0,
        max_retries: int = 2,
        client: httpx.AsyncClient | None = None,
        model_pricing_json: str | None = None,
        pricing_table: PricingTable | None = None,
    ) -> None:
        self._base_url = base_url.rstrip("/")
        self._api_key = api_key
        self._model_name = model_name
        self._fallback_model_name = fallback_model_name if fallback_model_name and fallback_model_name != model_name else None
        self._timeout = httpx.Timeout(timeout_seconds)
        self._max_retries = max(0, int(max_retries))
        self._client = client
        self._owns_client = client is None
        self._pricing = pricing_table or PricingTable.from_json(model_pricing_json)

    @property
    def model_name(self) -> str:
        return self._model_name

    def _get_client(self) -> httpx.AsyncClient:
        if self._client is None:
            self._client = httpx.AsyncClient(base_url=self._base_url, timeout=self._timeout)
        return self._client

    async def close(self) -> None:
        if self._owns_client and self._client is not None:
            await self._client.aclose()
            self._client = None

    def _headers(self) -> dict[str, str]:
        return {
            "Authorization": f"Bearer {self._api_key}",
            "Content-Type": "application/json",
            "Accept": "application/json",
        }

    def _payload(self, model: str, request: ModelRequest) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "model": model,
            "messages": [_message_payload(message) for message in request.messages],
            "stream": False,
        }
        if request.tools:
            payload["tools"] = [
                {
                    "type": "function",
                    "function": {
                        "name": tool.name,
                        "description": tool.description,
                        "parameters": tool.parameters,
                    },
                }
                for tool in request.tools
            ]
        if request.response_schema is not None:
            payload["response_format"] = {"type": "json_object"}
        return payload

    @staticmethod
    def _parse_tool_calls(raw_tool_calls: Any) -> list[ToolCallRequest]:
        if raw_tool_calls is None:
            return []
        if not isinstance(raw_tool_calls, list):
            raise ModelFormatError("model tool_calls was not a list")
        parsed: list[ToolCallRequest] = []
        for index, item in enumerate(raw_tool_calls):
            if not isinstance(item, dict):
                raise ModelFormatError("model tool call item invalid")
            function = item.get("function")
            if not isinstance(function, dict):
                raise ModelFormatError("model tool call function missing")
            name = function.get("name")
            if not isinstance(name, str) or not name.strip():
                raise ModelFormatError("model tool call name missing")
            raw_args = function.get("arguments", "{}")
            if isinstance(raw_args, str):
                try:
                    arguments = json.loads(raw_args) if raw_args.strip() else {}
                except json.JSONDecodeError as exc:
                    raise ModelFormatError("model tool call arguments were not valid JSON") from exc
            elif isinstance(raw_args, dict):
                arguments = raw_args
            else:
                raise ModelFormatError("model tool call arguments invalid")
            if not isinstance(arguments, dict):
                raise ModelFormatError("model tool call arguments must be an object")
            call_id = item.get("id")
            if not isinstance(call_id, str) or not call_id.strip():
                call_id = f"call-{index}-{uuid.uuid4().hex[:12]}"
            parsed.append(ToolCallRequest(call_id=call_id[:128], name=name, arguments=arguments))
        return parsed

    async def _call_model(self, model: str, request: ModelRequest) -> ProviderCompletion:
        client = self._get_client()
        started = time.perf_counter()
        try:
            response = await client.post(
                "/chat/completions",
                json=self._payload(model, request),
                headers=self._headers(),
                timeout=self._timeout,
            )
        except httpx.TimeoutException as exc:
            error = ModelTimeoutError("model request timed out")
            setattr(error, "retryable", True)
            raise error from exc
        except httpx.HTTPError as exc:
            error = ModelFailedError("model provider connection failed")
            setattr(error, "retryable", True)
            raise error from exc
        latency_ms = max(0, int((time.perf_counter() - started) * 1000))

        if response.status_code == 429 or response.status_code >= 500:
            error = ModelFailedError(f"model provider returned HTTP {response.status_code}")
            setattr(error, "retryable", True)
            raise error
        if response.status_code >= 400:
            # Never include response body because it may echo credentials or prompt content.
            raise ModelFailedError(f"model provider rejected request with HTTP {response.status_code}")

        try:
            document = response.json()
        except ValueError as exc:
            raise ModelFormatError("model provider response was not valid JSON") from exc
        if not isinstance(document, dict):
            raise ModelFormatError("model provider response envelope invalid")
        choices = document.get("choices")
        if not isinstance(choices, list) or not choices:
            raise ModelFormatError("model provider response had no choices")
        first_choice = choices[0]
        if not isinstance(first_choice, dict) or not isinstance(first_choice.get("message"), dict):
            raise ModelFormatError("model provider response message missing")
        message = first_choice["message"]
        content_raw = message.get("content")
        content = content_raw if isinstance(content_raw, str) else ""
        tool_calls = self._parse_tool_calls(message.get("tool_calls"))
        raw_finish = first_choice.get("finish_reason")
        if raw_finish in {"tool_calls", "function_call"}:
            finish_reason = "tool_calls"
        elif raw_finish == "length":
            finish_reason = "length"
        elif raw_finish == "error":
            finish_reason = "error"
        else:
            finish_reason = "stop"

        usage_raw = document.get("usage") if isinstance(document.get("usage"), dict) else {}
        input_tokens = parse_token_count(
            usage_raw.get("prompt_tokens") if "prompt_tokens" in usage_raw else usage_raw.get("input_tokens")
        )
        output_tokens = parse_token_count(
            usage_raw.get("completion_tokens")
            if "completion_tokens" in usage_raw
            else usage_raw.get("output_tokens")
        )
        cached_input_tokens = extract_cached_input_tokens(usage_raw)
        explicit_cost = extract_explicit_cost_microcents(usage_raw, document)

        response_model = document.get("model")
        resolved_model = (
            response_model.strip()
            if isinstance(response_model, str) and response_model.strip()
            else model
        )
        cost_microcents = calculate_cost_microcents(
            resolved_model,
            input_tokens,
            output_tokens,
            cached_input_tokens,
            explicit_cost_microcents=explicit_cost,
            pricing=self._pricing,
        )
        request_id = response.headers.get("x-request-id") or document.get("id") or f"openai-{uuid.uuid4().hex[:16]}"
        return ProviderCompletion(
            provider=self.name,
            model=str(resolved_model)[:128],
            content=content,
            tool_calls=tool_calls,
            finish_reason=finish_reason,  # type: ignore[arg-type]
            usage=TokenUsage(
                input_tokens=max(0, input_tokens),
                output_tokens=max(0, output_tokens),
                cost_microcents=max(0, cost_microcents),
            ),
            latency_ms=latency_ms,
            request_id=str(request_id)[:128],
        )

    async def generate(self, request: ModelRequest) -> ProviderCompletion:
        models = [self._model_name]
        if self._fallback_model_name:
            models.append(self._fallback_model_name)
        last_error: Exception | None = None
        for model in models:
            attempts = 1 + self._max_retries
            for attempt in range(attempts):
                try:
                    return await self._call_model(model, request)
                except (ModelTimeoutError, ModelFailedError, ModelFormatError) as exc:
                    last_error = exc
                    retryable = bool(getattr(exc, "retryable", False))
                    if not retryable:
                        raise
                    if attempt + 1 < attempts:
                        continue
                    # Retries for this model are exhausted; try fallback model if configured.
                    break
        if isinstance(last_error, ModelTimeoutError):
            raise last_error
        if isinstance(last_error, ModelFailedError):
            raise last_error
        if isinstance(last_error, ModelFormatError):
            raise last_error
        raise ModelFailedError("model provider failed")

    def supports(self, capability: str) -> bool:
        return capability in {"chat", "tools", "json"}


def create_openai_compatible_provider(settings: Any) -> OpenAICompatibleProvider:
    api_key = settings.model_api_key
    key_value = api_key.get_secret_value() if hasattr(api_key, "get_secret_value") else str(api_key or "")
    return OpenAICompatibleProvider(
        base_url=settings.model_base_url,
        api_key=key_value,
        model_name=settings.model_name,
        fallback_model_name=settings.fallback_model_name,
        timeout_seconds=float(settings.model_timeout_seconds),
        max_retries=int(settings.model_max_retries),
        model_pricing_json=getattr(settings, "model_pricing_json", None),
    )


__all__ = ["OpenAICompatibleProvider", "create_openai_compatible_provider"]
