"""Tool Gateway public contracts and call-store protocol."""
from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime
from typing import Any, Literal, Protocol

from pydantic import BaseModel, ConfigDict, Field

ToolStatus = Literal["OK", "WAITING_HUMAN", "REJECTED", "FAILED"]


class ToolInvokeResult(BaseModel):
    """Java `/api/internal/tools/invoke` result and internal gateway outcome."""

    model_config = ConfigDict(extra="ignore")

    status: ToolStatus
    data: dict[str, Any] = Field(default_factory=dict)
    error_code: str | None = None
    approval_id: str | None = None
    message: str = ""


@dataclass
class ToolGatewayResult:
    status: ToolStatus
    data: dict[str, Any] = field(default_factory=dict)
    error_code: str | None = None
    approval_id: str | None = None
    message: str = ""
    replayed: bool = False
    duration_ms: int = 0


@dataclass
class StoredToolCall:
    id: str
    run_id: str
    step_no: int
    agent_name: str | None
    tool_name: str
    call_id: str
    idempotency_key: str
    args_hash: str
    args_json_redacted: Any | None
    result_json_redacted: Any | None
    status: str
    error_code: str | None
    approval_id: str | None
    duration_ms: int | None
    finished_at: datetime | None
    created_at: datetime
    updated_at: datetime

    def recorded_result(self) -> ToolGatewayResult:
        payload = self.result_json_redacted if isinstance(self.result_json_redacted, dict) else {}
        status = self.status if self.status in {"OK", "WAITING_HUMAN", "REJECTED", "FAILED"} else "FAILED"
        data = payload.get("data") if isinstance(payload.get("data"), dict) else {}
        return ToolGatewayResult(
            status=status,  # type: ignore[arg-type]
            data=dict(data),
            error_code=self.error_code or payload.get("error_code"),
            approval_id=self.approval_id or payload.get("approval_id"),
            message=str(payload.get("message") or ""),
            replayed=True,
            duration_ms=self.duration_ms or 0,
        )


class ToolCallStore(Protocol):
    def find_by_call(self, run_id: str, call_id: str) -> StoredToolCall | None: ...

    def insert_call(self, record: StoredToolCall) -> None: ...

    def finish_call(
        self,
        record_id: str,
        *,
        status: str,
        result_json_redacted: Any | None,
        error_code: str | None,
        approval_id: str | None,
        duration_ms: int,
        finished_at: datetime,
        updated_at: datetime,
    ) -> None: ...
