"""Pydantic request contracts for knowledge management APIs."""
from __future__ import annotations

from datetime import datetime
from typing import Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, field_validator

KnowledgeDocType = Literal["POLICY", "SOP", "COMPLIANCE_RULE", "MARKETING_RULE"]
KnowledgeDocumentStatus = Literal["DRAFT", "PUBLISHED", "ARCHIVED"]


def _non_blank(value: str, field_name: str) -> str:
    if not value or not value.strip():
        raise ValueError(f"{field_name} must not be blank")
    return value


class KnowledgeDocumentCreateRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    store_id: UUID | None = None
    doc_type: KnowledgeDocType
    title: str = Field(min_length=1, max_length=255)
    version: str = Field(min_length=1, max_length=64)
    content: str = Field(min_length=1)
    effective_from: datetime | None = None
    effective_to: datetime | None = None
    source: str | None = Field(default=None, max_length=255)

    @field_validator("title", "version", "content")
    @classmethod
    def _not_blank(cls, value: str, info) -> str:
        return _non_blank(value, info.field_name)


class KnowledgeDocumentUpdateRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    title: str | None = Field(default=None, min_length=1, max_length=255)
    doc_type: KnowledgeDocType | None = None
    content: str | None = Field(default=None, min_length=1)
    effective_from: datetime | None = None
    effective_to: datetime | None = None
    source: str | None = Field(default=None, max_length=255)

    @field_validator("title", "content")
    @classmethod
    def _not_blank(cls, value: str | None, info) -> str | None:
        if value is None:
            return None
        return _non_blank(value, info.field_name)


class KnowledgeSearchRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    query: str = Field(min_length=1)
    store_id: UUID | None = None
    doc_type: KnowledgeDocType | None = None
    top_k: int | None = Field(default=None, ge=1, le=50)

    @field_validator("query")
    @classmethod
    def _query_not_blank(cls, value: str) -> str:
        return _non_blank(value, "query")


__all__ = [
    "KnowledgeDocType",
    "KnowledgeDocumentCreateRequest",
    "KnowledgeDocumentStatus",
    "KnowledgeDocumentUpdateRequest",
    "KnowledgeSearchRequest",
]
