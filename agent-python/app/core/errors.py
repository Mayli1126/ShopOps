"""Application error types and stable error-code helpers."""
from __future__ import annotations

from typing import Any

from app.core.error_codes import ErrorCode, ERROR_HTTP_STATUS, http_status_for


class AppError(Exception):
    """Expected application error mapped to the unified error envelope."""

    def __init__(
        self,
        code: ErrorCode | str,
        message: str | None = None,
        *,
        details: dict[str, Any] | None = None,
        http_status: int | None = None,
        stage: str | None = None,
    ) -> None:
        resolved_code = ErrorCode(code)
        super().__init__(message or resolved_code.value)
        self.code = resolved_code
        self.message = message or resolved_code.value
        self.details = details or {}
        self.http_status = http_status or http_status_for(resolved_code)
        self.stage = stage


def is_known_error_code(code: str) -> bool:
    return code in ERROR_HTTP_STATUS


__all__ = ["AppError", "ErrorCode", "ERROR_HTTP_STATUS", "http_status_for", "is_known_error_code"]
