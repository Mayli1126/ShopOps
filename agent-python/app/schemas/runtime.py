"""Pydantic contracts for runtime APIs (specs/openapi/agent-python.json)."""
from __future__ import annotations

from typing import Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, field_validator

RunStatus = Literal[
    "PENDING",
    "RUNNING",
    "WAITING_APPROVAL",
    "WAITING_CONFIRMATION",
    "WAITING_EVENT",
    "VERIFYING",
    "RESUMING",
    "SUCCEEDED",
    "FAILED",
    "MANUAL",
    "CANCELLED",
]
ExecutionMode = Literal["SINGLE", "MULTI"]


class RunCreateRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    store_id: UUID
    goal: str = Field(min_length=1)
    conversation_id: UUID | None = None
    execution_mode: ExecutionMode | None = None

    @field_validator("goal")
    @classmethod
    def _goal_non_blank(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("goal must not be blank")
        return value


class ChatRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    store_id: UUID
    message: str = Field(min_length=1)
    conversation_id: UUID | None = None

    @field_validator("message")
    @classmethod
    def _message_non_blank(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("message must not be blank")
        return value
