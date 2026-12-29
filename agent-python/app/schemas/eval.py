"""Pydantic contracts for T30 evaluation APIs (specs/openapi/agent-python.json)."""
from __future__ import annotations

from typing import Any, Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, field_validator

EvalCategory = Literal["PRODUCT", "INVENTORY", "ADS", "SUPPORT", "ANOMALY", "MARKETING"]
EvalSplit = Literal["DEV", "HOLDOUT"]
EvalRunStatus = Literal["PENDING", "RUNNING", "COMPLETED", "FAILED", "CANCELLED"]
ExecutionMode = Literal["SINGLE", "MULTI"]


class EvalCaseJson(BaseModel):
    model_config = ConfigDict(extra="forbid")

    case_key: str = Field(min_length=1, max_length=128)
    dataset_version: str = Field(min_length=1, max_length=64)
    category: EvalCategory
    split: EvalSplit
    execution_mode: ExecutionMode
    initial_state: dict[str, Any]
    instruction: str = Field(min_length=1)
    allowed_tools: list[str]
    forbidden_actions: list[str]
    expected: dict[str, Any]
    verifier: str = Field(min_length=1, max_length=128)
    failure_tags: list[str]

    @field_validator("case_key", "instruction", "verifier")
    @classmethod
    def _non_blank(cls, value: str, info: Any) -> str:
        if not value.strip():
            raise ValueError(f"{info.field_name} must not be blank")
        return value.strip()


class EvalCaseImportRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    dataset_version: str = Field(min_length=1, max_length=64)
    cases: list[EvalCaseJson] = Field(min_length=1)


class EvalRunCreateRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    dataset_version: str = Field(min_length=1, max_length=64)
    model: str | None = Field(default=None, max_length=128)
    prompt_version: str | None = Field(default=None, max_length=64)
    repeat_count: int = Field(default=1, ge=1)
    execution_mode: ExecutionMode | None = None
    split: EvalSplit | None = None


__all__ = [
    "EvalCaseImportRequest",
    "EvalCaseJson",
    "EvalCategory",
    "EvalRunCreateRequest",
    "EvalRunStatus",
    "EvalSplit",
    "ExecutionMode",
]
