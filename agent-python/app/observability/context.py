"""Request/run scoped logging context backed by contextvars."""
from __future__ import annotations

from contextlib import contextmanager
from contextvars import ContextVar, Token
from typing import Any, Iterator

CONTEXT_FIELDS = (
    "trace_id",
    "request_id",
    "run_id",
    "user_id",
    "store_id",
    "agent_name",
    "tool_name",
    "approval_id",
    "checkpoint_id",
)

_VARS: dict[str, ContextVar[str | None]] = {
    field: ContextVar(f"shopops_{field}", default=None) for field in CONTEXT_FIELDS
}


def set_context(**values: Any) -> dict[str, Token[str | None]]:
    tokens: dict[str, Token[str | None]] = {}
    for key, value in values.items():
        if key not in _VARS:
            raise KeyError(f"unsupported log context field: {key}")
        tokens[key] = _VARS[key].set(None if value is None else str(value))
    return tokens


def reset_context(tokens: dict[str, Token[str | None]]) -> None:
    for key, token in tokens.items():
        _VARS[key].reset(token)


def get_context() -> dict[str, str | None]:
    return {field: _VARS[field].get() for field in CONTEXT_FIELDS}


def get_context_value(field: str) -> str | None:
    if field not in _VARS:
        return None
    return _VARS[field].get()


@contextmanager
def bind_context(**values: Any) -> Iterator[None]:
    tokens = set_context(**values)
    try:
        yield
    finally:
        reset_context(tokens)
