"""Trace/request correlation ID resolution (IMP §11.2)."""
from __future__ import annotations

from app.core.ids import new_uuid7_str, normalize_uuid


def resolve_correlation_ids(
    trace_id_header: str | None,
    request_id_header: str | None,
) -> tuple[str, str]:
    """Pass through valid UUID correlation IDs; otherwise generate UUIDv7."""
    trace_id = normalize_uuid(trace_id_header) or new_uuid7_str()
    request_id = normalize_uuid(request_id_header) or new_uuid7_str()
    return trace_id, request_id
