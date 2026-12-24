"""Model Gateway request/response contracts and provider protocol."""
from __future__ import annotations

from typing import Any, Literal, Protocol

from pydantic import BaseModel, ConfigDict, Field, model_validator

ChatRole = Literal["system", "user", "assistant", "tool"]
FinishReason = Literal["stop", "tool_calls", "length", "error"]


class ChatMessage(BaseModel):
    model_config = ConfigDict(extra="forbid")

    role: ChatRole
    content: str
    name: str | None = None
    tool_call_id: str | None = None


class ToolDefinition(BaseModel):
    model_config = ConfigDict(extra="forbid")

    name: str
    description: str
    parameters: dict[str, Any]


class ToolCallRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    call_id: str
    name: str
    arguments: dict[str, Any]


class ModelRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    run_id: str | None = None
    step_no: int = Field(default=0, ge=0)
    purpose: str = "agent"
    prompt_version: str | None = None
    messages: list[ChatMessage]
    tools: list[ToolDefinition] = Field(default_factory=list)
    response_schema: dict[str, Any] | None = None


class TokenUsage(BaseModel):
    model_config = ConfigDict(extra="forbid")

    input_tokens: int = Field(default=0, ge=0)
    output_tokens: int = Field(default=0, ge=0)
    cost_microcents: int = Field(default=0, ge=0)


class ProviderCompletion(BaseModel):
    model_config = ConfigDict(extra="forbid")

    provider: str
    model: str
    content: str
    tool_calls: list[ToolCallRequest] = Field(default_factory=list)
    finish_reason: FinishReason = "stop"
    usage: TokenUsage = Field(default_factory=TokenUsage)
    latency_ms: int = Field(default=0, ge=0)
    request_id: str


class ModelCallMetadata(BaseModel):
    """Maps to the agent_model_calls metadata fields; no prompt content."""

    model_config = ConfigDict(extra="forbid")

    provider: str
    model: str
    purpose: str
    step_no: int
    prompt_version: str | None = None
    request_id: str | None = None
    input_tokens: int = 0
    output_tokens: int = 0
    cost_microcents: int = 0
    latency_ms: int = 0
    status: Literal["OK", "FAILED"] = "OK"
    error_code: str | None = None


class ModelResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    content: str
    structured_output: Any | None = None
    tool_calls: list[ToolCallRequest] = Field(default_factory=list)
    finish_reason: FinishReason = "stop"
    metadata: ModelCallMetadata


class FakeTurn(BaseModel):
    """One deterministic Fake Model output or failure instruction."""

    model_config = ConfigDict(extra="forbid")

    kind: Literal[
        "text",
        "structured",
        "tool_calls",
        "timeout",
        "format_error",
        "provider_error",
    ] = "text"
    content: str = "fake response"
    structured_output: Any | None = None
    tool_calls: list[ToolCallRequest] = Field(default_factory=list)
    input_tokens: int | None = Field(default=None, ge=0)
    output_tokens: int | None = Field(default=None, ge=0)
    cost_microcents: int | None = Field(default=None, ge=0)
    simulated_latency_ms: int = Field(default=0, ge=0)

    @model_validator(mode="after")
    def _validate_turn(self) -> "FakeTurn":
        if self.kind == "tool_calls" and not self.tool_calls:
            raise ValueError("tool_calls turn requires at least one tool call")
        return self


class ModelProvider(Protocol):
    name: str

    async def generate(self, request: ModelRequest) -> ProviderCompletion: ...
