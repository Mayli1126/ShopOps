"""Shared Redis-backed idempotency store for knowledge writes with in-memory fallback (A3)."""
from __future__ import annotations

import copy
import hashlib
import json
import logging
import threading
import time
from dataclasses import dataclass
from typing import Any, Protocol

from app.core.errors import AppError, ErrorCode
from app.observability.logging import log_event

logger = logging.getLogger("shopops.knowledge")

DEFAULT_TTL_SECONDS = 86400
DEFAULT_IN_PROGRESS_TTL_SECONDS = 120


def build_idempotency_key(endpoint: str, actor_id: str, idempotency_key: str) -> str:
    raw = f"{endpoint}|{actor_id}|{idempotency_key}"
    digest = hashlib.sha256(raw.encode("utf-8")).hexdigest()
    return f"shopops:kb:idem:{digest}"


@dataclass(frozen=True)
class ClaimResult:
    acquired: bool
    replayed_result: dict[str, Any] | None = None


class IdempotencyStore(Protocol):
    def claim(self, key: str, request_hash: str) -> ClaimResult: ...

    def complete(self, key: str, request_hash: str, result: dict[str, Any]) -> None: ...

    def release(self, key: str) -> None: ...

    def close(self) -> None: ...


class InMemoryIdempotencyStore:
    """Thread-safe TTL idempotency store for tests and graceful Redis fallback."""

    def __init__(
        self,
        *,
        ttl_seconds: int = DEFAULT_TTL_SECONDS,
        in_progress_ttl_seconds: int = DEFAULT_IN_PROGRESS_TTL_SECONDS,
    ) -> None:
        self._ttl = max(1, int(ttl_seconds))
        self._in_progress_ttl = max(1, int(in_progress_ttl_seconds))
        self._entries: dict[str, tuple[float, dict[str, Any]]] = {}
        self._lock = threading.Lock()

    def _evict_expired(self, now: float) -> None:
        expired = [key for key, (expires_at, _val) in self._entries.items() if expires_at <= now]
        for key in expired:
            self._entries.pop(key, None)

    def claim(self, key: str, request_hash: str) -> ClaimResult:
        now = time.monotonic()
        with self._lock:
            self._evict_expired(now)
            existing = self._entries.get(key)
            if existing is None:
                self._entries[key] = (
                    now + self._in_progress_ttl,
                    {"state": "IN_PROGRESS", "hash": request_hash},
                )
                return ClaimResult(acquired=True)
            _exp, entry = existing
            if entry.get("hash") != request_hash:
                raise AppError(
                    ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Idempotency-Key was already used with a different request",
                    stage="knowledge_idempotency",
                )
            if entry.get("state") == "DONE":
                return ClaimResult(
                    acquired=False,
                    replayed_result=copy.deepcopy(entry.get("result") or {}),
                )
            raise AppError(
                ErrorCode.REQUEST_IN_PROGRESS,
                "request with this Idempotency-Key is currently in progress",
                stage="knowledge_idempotency",
            )

    def complete(self, key: str, request_hash: str, result: dict[str, Any]) -> None:
        now = time.monotonic()
        with self._lock:
            self._evict_expired(now)
            self._entries[key] = (
                now + self._ttl,
                {"state": "DONE", "hash": request_hash, "result": copy.deepcopy(result)},
            )

    def release(self, key: str) -> None:
        with self._lock:
            self._entries.pop(key, None)

    def close(self) -> None:
        with self._lock:
            self._entries.clear()


class RedisIdempotencyStore:
    """Multi-replica safe Redis idempotency store with atomic SET NX EX and fallback."""

    def __init__(
        self,
        *,
        redis_client: Any,
        ttl_seconds: int = DEFAULT_TTL_SECONDS,
        in_progress_ttl_seconds: int = DEFAULT_IN_PROGRESS_TTL_SECONDS,
        fallback: InMemoryIdempotencyStore | None = None,
    ) -> None:
        self._client = redis_client
        self._ttl = max(1, int(ttl_seconds))
        self._in_progress_ttl = max(1, int(in_progress_ttl_seconds))
        self._fallback = fallback or InMemoryIdempotencyStore(
            ttl_seconds=ttl_seconds,
            in_progress_ttl_seconds=in_progress_ttl_seconds,
        )

    def _warn_fallback(self, op: str, exc: Exception) -> None:
        log_event(
            logger,
            logging.WARNING,
            "knowledge.idempotency_redis_unavailable",
            "redis idempotency store unavailable; falling back to local memory",
            operation=op,
            error_type=type(exc).__name__,
        )

    def claim(self, key: str, request_hash: str) -> ClaimResult:
        placeholder = json.dumps(
            {"state": "IN_PROGRESS", "hash": request_hash},
            ensure_ascii=False,
            separators=(",", ":"),
        )
        try:
            for _attempt in range(2):
                if self._client.set(key, placeholder, nx=True, ex=self._in_progress_ttl):
                    return ClaimResult(acquired=True)
                raw = self._client.get(key)
                if raw is None:
                    continue
                entry = json.loads(raw)
                if entry.get("hash") != request_hash:
                    raise AppError(
                        ErrorCode.IDEMPOTENCY_CONFLICT,
                        "Idempotency-Key was already used with a different request",
                        stage="knowledge_idempotency",
                    )
                if entry.get("state") == "DONE":
                    return ClaimResult(
                        acquired=False,
                        replayed_result=copy.deepcopy(entry.get("result") or {}),
                    )
                raise AppError(
                    ErrorCode.REQUEST_IN_PROGRESS,
                    "request with this Idempotency-Key is currently in progress",
                    stage="knowledge_idempotency",
                )
            return ClaimResult(acquired=True)
        except AppError:
            raise
        except Exception as exc:
            self._warn_fallback("claim", exc)
            return self._fallback.claim(key, request_hash)

    def complete(self, key: str, request_hash: str, result: dict[str, Any]) -> None:
        payload = json.dumps(
            {"state": "DONE", "hash": request_hash, "result": result},
            ensure_ascii=False,
            separators=(",", ":"),
            default=str,
        )
        try:
            self._client.set(key, payload, ex=self._ttl)
        except Exception as exc:
            self._warn_fallback("complete", exc)
            self._fallback.complete(key, request_hash, result)

    def release(self, key: str) -> None:
        try:
            self._client.delete(key)
        except Exception as exc:
            self._warn_fallback("release", exc)
            self._fallback.release(key)

    def close(self) -> None:
        close_fn = getattr(self._client, "close", None)
        if close_fn is not None:
            try:
                close_fn()
            except Exception:
                pass
        self._fallback.close()


def create_idempotency_store(settings: Any) -> IdempotencyStore:
    env = str(getattr(settings, "shopops_env", "") or "").lower()
    raw_url = getattr(settings, "redis_url", None)
    redis_url = raw_url.get_secret_value() if hasattr(raw_url, "get_secret_value") else str(raw_url or "")
    if env == "test" or not redis_url.strip():
        return InMemoryIdempotencyStore()
    try:
        import redis

        client = redis.Redis.from_url(
            redis_url.strip(),
            decode_responses=True,
            socket_timeout=2.0,
            socket_connect_timeout=2.0,
        )
        return RedisIdempotencyStore(redis_client=client)
    except Exception as exc:
        log_event(
            logger,
            logging.WARNING,
            "knowledge.idempotency_redis_unavailable",
            "failed to initialize redis idempotency client; using local memory",
            error_type=type(exc).__name__,
        )
        return InMemoryIdempotencyStore()


__all__ = [
    "ClaimResult",
    "IdempotencyStore",
    "InMemoryIdempotencyStore",
    "RedisIdempotencyStore",
    "build_idempotency_key",
    "create_idempotency_store",
]
