"""Basic PII/secret redaction for logs and structured fields (IMP §11.1/§14.6)."""
from __future__ import annotations

import re
from typing import Any

REDACTED = "[REDACTED]"

# Counter fields that legitimately contain "token" in their name.
_SAFE_KEYS = {
    "token_input",
    "token_output",
    "token_count",
    "input_tokens",
    "output_tokens",
    "total_tokens",
    "max_tokens",
    "prompt_key",
    "idempotency_key",
    "request_key",
}

_SENSITIVE_KEY_MARKERS = (
    "password",
    "passwd",
    "secret",
    "authorization",
    "cookie",
    "api_key",
    "private_key",
    "encryption_key",
    "token_ciphertext",
    "access_token",
    "refresh_token",
    "id_token",
    "csrf_token",
    "jwt",
    "phone",
    "mobile",
    "address",
    "email",
    "id_card",
    "full_name",
    "receiver_name",
)

_PEM_RE = re.compile(
    r"-----BEGIN [A-Z0-9 ]*(?:PRIVATE KEY|CERTIFICATE)-----.*?-----END [A-Z0-9 ]*(?:PRIVATE KEY|CERTIFICATE)-----",
    re.S,
)
_BEARER_RE = re.compile(r"(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+")
_JWT_RE = re.compile(r"\beyJ[A-Za-z0-9_-]*\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\b")
_EMAIL_RE = re.compile(r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b")
_CN_PHONE_RE = re.compile(r"\b1[3-9]\d{9}\b")


def _key_is_sensitive(key: str) -> bool:
    normalized = key.strip().lower()
    if normalized in _SAFE_KEYS:
        return False
    if normalized in {"token", "secret", "password", "authorization", "cookie"}:
        return True
    if normalized.endswith(("_password", "_passwd", "_secret", "_token")):
        return True
    return any(marker in normalized for marker in _SENSITIVE_KEY_MARKERS)


def redact_text(value: str) -> str:
    """Redact common secret/PII shapes embedded in free-form strings."""
    result = _PEM_RE.sub(REDACTED, value)
    result = _BEARER_RE.sub(f"Bearer {REDACTED}", result)
    result = _JWT_RE.sub(REDACTED, result)
    result = _EMAIL_RE.sub(REDACTED, result)
    result = _CN_PHONE_RE.sub(REDACTED, result)
    return result


def redact_value(value: Any, *, depth: int = 0) -> Any:
    if depth > 8:
        return REDACTED
    if isinstance(value, dict):
        return {
            str(key): REDACTED if _key_is_sensitive(str(key)) else redact_value(item, depth=depth + 1)
            for key, item in value.items()
        }
    if isinstance(value, (list, tuple, set)):
        return [redact_value(item, depth=depth + 1) for item in value]
    if isinstance(value, str):
        return redact_text(value)
    return value


def redact_mapping(mapping: dict[str, Any]) -> dict[str, Any]:
    return {str(key): REDACTED if _key_is_sensitive(str(key)) else redact_value(value) for key, value in mapping.items()}
