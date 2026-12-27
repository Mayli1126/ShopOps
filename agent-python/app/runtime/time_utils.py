"""UTC datetime helpers for MySQL DATETIME(3) columns (naive UTC storage)."""
from __future__ import annotations

from datetime import datetime, timedelta, timezone


def utc_now() -> datetime:
    """Return current UTC time as naive datetime for DATETIME(3) columns."""
    return datetime.now(timezone.utc).replace(tzinfo=None)


def to_db_utc(value: datetime) -> datetime:
    """Normalize an aware/naive datetime to naive UTC."""
    if value.tzinfo is None:
        return value
    return value.astimezone(timezone.utc).replace(tzinfo=None)


def parse_iso_datetime(value: str) -> datetime:
    """Parse ISO-8601 datetime (accepting trailing Z) into naive UTC."""
    text = value.strip()
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    parsed = datetime.fromisoformat(text)
    return to_db_utc(parsed)


def isoformat_utc(value: datetime | None) -> str | None:
    if value is None:
        return None
    normalized = to_db_utc(value)
    return normalized.isoformat(timespec="milliseconds") + "Z"


def hours_from_now(hours: int) -> datetime:
    return utc_now() + timedelta(hours=hours)
