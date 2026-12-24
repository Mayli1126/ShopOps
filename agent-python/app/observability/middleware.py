"""HTTP correlation context, access logging and security headers."""
from __future__ import annotations

import json
import logging
import time
from typing import Any

from starlette.types import ASGIApp, Message, Receive, Scope, Send

from app.observability.context import reset_context, set_context
from app.observability.logging import log_event
from app.observability.trace import resolve_correlation_ids

logger = logging.getLogger("shopops.http")

_SECURITY_HEADERS = (
    (b"x-content-type-options", b"nosniff"),
    (b"x-frame-options", b"SAMEORIGIN"),
    (b"referrer-policy", b"strict-origin-when-cross-origin"),
    (b"permissions-policy", b"camera=(), microphone=(), geolocation=()"),
)


def _header_value(raw_headers: list[tuple[bytes, bytes]], name: bytes) -> str | None:
    target = name.lower()
    for key, value in raw_headers:
        if key.lower() == target:
            return value.decode("latin-1")
    return None


def _append_headers(raw_headers: list[tuple[bytes, bytes]], additions: list[tuple[bytes, bytes]]) -> list[tuple[bytes, bytes]]:
    existing = {key.lower() for key, _ in raw_headers}
    merged = list(raw_headers)
    for key, value in additions:
        if key.lower() not in existing:
            merged.append((key, value))
    return merged


class SecurityHeadersMiddleware:
    """Add baseline security response headers to every HTTP response."""

    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        async def send_with_headers(message: Message) -> None:
            if message["type"] == "http.response.start":
                message = {
                    **message,
                    "headers": _append_headers(list(message.get("headers", [])), list(_SECURITY_HEADERS)),
                }
            await send(message)

        await self.app(scope, receive, send_with_headers)


class RequestContextMiddleware:
    """Resolve trace/request IDs, bind log context and log one HTTP event."""

    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        raw_headers = list(scope.get("headers", []))
        trace_id, request_id = resolve_correlation_ids(
            _header_value(raw_headers, b"x-trace-id"),
            _header_value(raw_headers, b"x-request-id"),
        )
        state = scope.setdefault("state", {})
        state["trace_id"] = trace_id
        state["request_id"] = request_id

        tokens = set_context(trace_id=trace_id, request_id=request_id)
        started = time.perf_counter()
        status_code = 500
        response_started = False
        error_type: str | None = None

        async def send_with_context(message: Message) -> None:
            nonlocal status_code, response_started
            if message["type"] == "http.response.start":
                response_started = True
                status_code = int(message["status"])
                message = {
                    **message,
                    "headers": _append_headers(
                        list(message.get("headers", [])),
                        [
                            (b"x-trace-id", trace_id.encode("ascii")),
                            (b"x-request-id", request_id.encode("ascii")),
                        ],
                    ),
                }
            await send(message)

        try:
            await self.app(scope, receive, send_with_context)
        except Exception as exc:  # pragma: no cover - exercised through test route
            error_type = type(exc).__name__
            if response_started:
                raise
            status_code = 500
            body = json.dumps(
                {
                    "code": "INTERNAL_ERROR",
                    "message": "internal error",
                    "details": {},
                    "trace_id": trace_id,
                    "request_id": request_id,
                },
                ensure_ascii=False,
                separators=(",", ":"),
            ).encode("utf-8")
            await send_with_context(
                {
                    "type": "http.response.start",
                    "status": 500,
                    "headers": [
                        (b"content-type", b"application/json; charset=utf-8"),
                        (b"content-length", str(len(body)).encode("ascii")),
                        *_SECURITY_HEADERS,
                    ],
                }
            )
            await send_with_context({"type": "http.response.body", "body": body})
        finally:
            duration_ms = int((time.perf_counter() - started) * 1000)
            log_event(
                logger,
                logging.INFO if error_type is None else logging.ERROR,
                "http.request",
                "request failed" if error_type else "request completed",
                method=scope.get("method"),
                path=scope.get("path"),
                status=status_code,
                duration_ms=duration_ms,
                error_type=error_type,
            )
            reset_context(tokens)
