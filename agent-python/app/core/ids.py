"""Identifier helpers.

Business/correlation IDs are UUIDv7 per IMP §1.1. Incoming correlation headers
are accepted when they are valid UUID strings of any version.
"""
from __future__ import annotations

import os
import time
import uuid


def new_uuid7() -> uuid.UUID:
    """Generate an RFC 9562 UUIDv7 without an external dependency."""
    timestamp_ms = time.time_ns() // 1_000_000
    random_bits = int.from_bytes(os.urandom(10), "big")

    value = (timestamp_ms & 0xFFFFFFFFFFFF) << 80
    value |= 0x7 << 76
    value |= ((random_bits >> 62) & 0xFFF) << 64
    value |= 0b10 << 62
    value |= random_bits & ((1 << 62) - 1)
    return uuid.UUID(int=value)


def new_uuid7_str() -> str:
    return str(new_uuid7())


def normalize_uuid(value: str | None) -> str | None:
    """Return canonical lowercase UUID text, or None when invalid."""
    if value is None:
        return None
    candidate = value.strip()
    if not candidate:
        return None
    try:
        return str(uuid.UUID(candidate))
    except (ValueError, AttributeError, TypeError):
        return None
