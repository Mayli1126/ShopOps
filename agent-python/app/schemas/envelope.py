"""Unified success/error envelopes (IMP §1.5, §9.1)."""
from __future__ import annotations

from typing import Any

from fastapi import Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict

from app.core.error_codes import http_status_for
from app.core.errors import ErrorCode
from app.core.ids import new_uuid7_str


class SuccessEnvelope(BaseModel):
    model_config = ConfigDict(extra="forbid")

    code: str = "OK"
    message: str = "success"
    data: Any
    trace_id: str
    request_id: str


class ErrorResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    code: ErrorCode
    message: str
    details: dict[str, Any]
    trace_id: str
    request_id: str


def request_ids(request: Request) -> tuple[str, str]:
    trace_id = getattr(request.state, "trace_id", None) or new_uuid7_str()
    request_id = getattr(request.state, "request_id", None) or new_uuid7_str()
    return str(trace_id), str(request_id)


def error_payload(
    request: Request,
    code: ErrorCode | str,
    message: str,
    details: dict[str, Any] | None = None,
) -> dict[str, Any]:
    trace_id, request_id = request_ids(request)
    resolved = ErrorCode(code)
    return ErrorResponse(
        code=resolved,
        message=message,
        details=details or {},
        trace_id=trace_id,
        request_id=request_id,
    ).model_dump(mode="json")


def success_response(
    request: Request,
    data: Any,
    *,
    status_code: int = 200,
    message: str = "success",
) -> JSONResponse:
    trace_id, request_id = request_ids(request)
    payload = SuccessEnvelope(
        code="OK",
        message=message,
        data=data,
        trace_id=trace_id,
        request_id=request_id,
    ).model_dump(mode="json")
    return JSONResponse(status_code=status_code, content=payload)


def error_response(
    request: Request,
    code: ErrorCode | str,
    message: str,
    *,
    details: dict[str, Any] | None = None,
    status_code: int | None = None,
) -> JSONResponse:
    resolved = ErrorCode(code)
    resolved_status = status_code or http_status_for(resolved)
    return JSONResponse(
        status_code=resolved_status,
        content=error_payload(request, resolved, message, details),
    )
