"""Global exception handlers.

Responses always use the unified error envelope, never include stack traces or
raw validation input values.
"""
from __future__ import annotations

import logging

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException as StarletteHTTPException

from app.core.errors import AppError, ErrorCode
from app.observability.logging import log_event
from app.schemas.envelope import error_response

logger = logging.getLogger("shopops.errors")


def _http_exception_mapping(status_code: int) -> tuple[ErrorCode, str, dict]:
    if status_code == 400:
        return ErrorCode.VALIDATION_ERROR, "validation failed", {}
    if status_code == 401:
        return ErrorCode.UNAUTHORIZED, "unauthorized", {}
    if status_code == 403:
        return ErrorCode.FORBIDDEN, "forbidden", {}
    if status_code == 404:
        return ErrorCode.NOT_FOUND, "not found", {}
    if status_code == 405:
        return ErrorCode.VALIDATION_ERROR, "method not allowed", {"reason": "method_not_allowed"}
    if status_code == 409:
        return ErrorCode.STATE_CONFLICT, "state conflict", {}
    if status_code == 429:
        return ErrorCode.RATE_LIMITED, "rate limited", {}
    if status_code == 501:
        return ErrorCode.NOT_IMPLEMENTED, "not implemented", {}
    if status_code == 503:
        return ErrorCode.INTERNAL_ERROR, "service unavailable", {}
    return ErrorCode.INTERNAL_ERROR, "request failed", {}


def register_exception_handlers(app: FastAPI) -> None:
    @app.exception_handler(AppError)
    async def handle_app_error(request: Request, exc: AppError) -> JSONResponse:
        log_event(
            logger,
            logging.WARNING,
            "app.error",
            "application error",
            status=exc.http_status,
            error_type=exc.code.value,
            stage=exc.stage,
        )
        return error_response(
            request,
            exc.code,
            exc.message,
            details=exc.details,
            status_code=exc.http_status,
        )

    @app.exception_handler(RequestValidationError)
    async def handle_validation_error(request: Request, exc: RequestValidationError) -> JSONResponse:
        safe_errors = [
            {
                "loc": [str(part) for part in err.get("loc", ())],
                "type": str(err.get("type", "validation_error")),
                "msg": str(err.get("msg", "invalid value")),
            }
            for err in exc.errors()
        ]
        log_event(
            logger,
            logging.WARNING,
            "request.validation_failed",
            "request validation failed",
            status=400,
            error_type=ErrorCode.VALIDATION_ERROR.value,
        )
        return error_response(
            request,
            ErrorCode.VALIDATION_ERROR,
            "validation failed",
            details={"errors": safe_errors},
            status_code=400,
        )

    @app.exception_handler(StarletteHTTPException)
    async def handle_http_exception(request: Request, exc: StarletteHTTPException) -> JSONResponse:
        code, message, details = _http_exception_mapping(exc.status_code)
        log_event(
            logger,
            logging.WARNING,
            "http.error",
            "http error",
            status=exc.status_code,
            error_type=code.value,
        )
        return error_response(
            request,
            code,
            message,
            details=details,
            status_code=exc.status_code if exc.status_code in {400, 401, 403, 404, 405, 409, 429, 501, 503} else 500,
        )

    @app.exception_handler(Exception)
    async def handle_unexpected_error(request: Request, exc: Exception) -> JSONResponse:
        log_event(
            logger,
            logging.ERROR,
            "app.unhandled_error",
            "unhandled application error",
            status=500,
            error_type=type(exc).__name__,
        )
        return error_response(
            request,
            ErrorCode.INTERNAL_ERROR,
            "internal error",
            status_code=500,
        )
