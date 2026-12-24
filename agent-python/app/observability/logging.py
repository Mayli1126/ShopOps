"""JSON structured logging matching IMP §11.1."""
from __future__ import annotations

import json
import logging
import sys
import threading
from datetime import datetime, timezone
from typing import Any, TextIO

from app.observability.context import get_context
from app.observability.redaction import redact_mapping, redact_text

SERVICE_LOG_NAME = "python"

CANONICAL_FIELDS = (
    "ts",
    "level",
    "service",
    "trace_id",
    "request_id",
    "run_id",
    "user_id",
    "store_id",
    "event",
    "agent_name",
    "tool_name",
    "approval_id",
    "status",
    "error_type",
    "duration_ms",
    "checkpoint_id",
    "message",
)

_RESERVED_RECORD_ATTRS = {
    "args",
    "asctime",
    "created",
    "exc_info",
    "exc_text",
    "filename",
    "funcName",
    "levelname",
    "levelno",
    "lineno",
    "module",
    "msecs",
    "message",
    "msg",
    "name",
    "pathname",
    "process",
    "processName",
    "relativeCreated",
    "stack_info",
    "thread",
    "threadName",
    "taskName",
}

_SETUP_LOCK = threading.Lock()


def _utc_timestamp() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


class JsonFormatter(logging.Formatter):
    """Serialize each record as one JSON line with the canonical field schema."""

    def format(self, record: logging.LogRecord) -> str:
        context = get_context()
        event = getattr(record, "event", None) or record.name
        message = record.getMessage()
        exc_info = record.exc_info
        error_type = getattr(record, "error_type", None)
        if error_type is None and exc_info and exc_info[0] is not None:
            error_type = exc_info[0].__name__

        payload: dict[str, Any] = {
            "ts": _utc_timestamp(),
            "level": record.levelname.lower(),
            "service": SERVICE_LOG_NAME,
            "trace_id": getattr(record, "trace_id", None) or context.get("trace_id"),
            "request_id": getattr(record, "request_id", None) or context.get("request_id"),
            "run_id": getattr(record, "run_id", None) or context.get("run_id"),
            "user_id": getattr(record, "user_id", None) or context.get("user_id"),
            "store_id": getattr(record, "store_id", None) or context.get("store_id"),
            "event": event,
            "agent_name": getattr(record, "agent_name", None) or context.get("agent_name"),
            "tool_name": getattr(record, "tool_name", None) or context.get("tool_name"),
            "approval_id": getattr(record, "approval_id", None) or context.get("approval_id"),
            "status": getattr(record, "status", None),
            "error_type": error_type,
            "duration_ms": getattr(record, "duration_ms", None),
            "checkpoint_id": getattr(record, "checkpoint_id", None) or context.get("checkpoint_id"),
            "message": redact_text(message),
        }

        extras: dict[str, Any] = {}
        for key, value in record.__dict__.items():
            if key in _RESERVED_RECORD_ATTRS or key in CANONICAL_FIELDS or key.startswith("_"):
                continue
            extras[key] = value
        if extras:
            payload.update(redact_mapping(extras))

        return json.dumps(payload, ensure_ascii=False, separators=(",", ":"), default=str)


def setup_logging(level: str = "INFO", stream: TextIO | None = None) -> None:
    """Configure root logging to emit JSON lines; safe to call repeatedly."""
    with _SETUP_LOCK:
        target = stream if stream is not None else sys.stdout
        handler = logging.StreamHandler(target)
        handler.setFormatter(JsonFormatter())

        root = logging.getLogger()
        root.handlers.clear()
        root.addHandler(handler)
        root.setLevel(level.upper())

        for logger_name in ("uvicorn", "uvicorn.error", "uvicorn.access"):
            uv_logger = logging.getLogger(logger_name)
            uv_logger.handlers.clear()
            uv_logger.propagate = True
        logging.getLogger("uvicorn.access").disabled = True


def get_logger(name: str) -> logging.Logger:
    return logging.getLogger(name)


def log_event(
    logger: logging.Logger,
    level: int | str,
    event: str,
    message: str,
    **fields: Any,
) -> None:
    """Emit a structured event without passing arbitrary LogRecord internals."""
    safe_fields = {key: value for key, value in fields.items() if key not in {"message", "event", "msg", "args"}}
    log_level = logging._nameToLevel.get(level.upper(), logging.INFO) if isinstance(level, str) else level
    logger.log(log_level, message, extra={"event": event, **safe_fields})
