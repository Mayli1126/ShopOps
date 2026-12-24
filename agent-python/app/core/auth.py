"""User access-token verification and internal service credential checks."""
from __future__ import annotations

import hmac
import uuid
from typing import Any

import jwt
from pydantic import BaseModel, ConfigDict

from app.core.config import ShopOpsSettings
from app.core.errors import AppError, ErrorCode
from app.core.jwks import (
    KeyProvider,
    KeyUnavailableError,
    SigningKeyNotFoundError,
)


class AuthenticatedUser(BaseModel):
    model_config = ConfigDict(extra="forbid")

    user_id: str
    platform_role: str | None = None
    claims: dict[str, Any]


def _unauthorized() -> AppError:
    return AppError(ErrorCode.UNAUTHORIZED, "unauthorized", stage="auth")


def _key_unavailable() -> AppError:
    return AppError(
        ErrorCode.INTERNAL_ERROR,
        "authentication key unavailable",
        http_status=500,
        stage="jwks",
    )


async def verify_access_token(
    token: str,
    settings: ShopOpsSettings,
    key_provider: KeyProvider,
) -> AuthenticatedUser:
    if not token:
        raise _unauthorized()

    try:
        header = jwt.get_unverified_header(token)
    except jwt.InvalidTokenError as exc:
        raise _unauthorized() from exc

    if header.get("alg") != "RS256":
        raise _unauthorized()
    kid = header.get("kid")
    if kid is not None and not isinstance(kid, str):
        raise _unauthorized()

    try:
        key = await key_provider.get_signing_key(kid)
    except SigningKeyNotFoundError as exc:
        raise _unauthorized() from exc
    except KeyUnavailableError as exc:
        raise _key_unavailable() from exc

    try:
        payload = jwt.decode(
            token,
            key,
            algorithms=["RS256"],
            audience=settings.jwt_audience,
            issuer=settings.jwt_issuer,
            options={"require": ["exp", "iss", "aud", "sub", "jti"]},
        )
    except jwt.InvalidTokenError as exc:
        raise _unauthorized() from exc

    subject = payload.get("sub")
    jti = payload.get("jti")
    if not isinstance(subject, str) or not isinstance(jti, str) or not jti:
        raise _unauthorized()
    try:
        user_id = str(uuid.UUID(subject))
    except (ValueError, TypeError) as exc:
        raise _unauthorized() from exc

    platform_role = payload.get("platform_role")
    if platform_role is not None and not isinstance(platform_role, str):
        raise _unauthorized()

    return AuthenticatedUser(
        user_id=user_id,
        platform_role=platform_role,
        claims=dict(payload),
    )


def verify_service_token(provided: str | None, expected: Any) -> bool:
    """Constant-time service token comparison; never logs the secret."""
    if provided is None or not isinstance(provided, str) or not provided:
        return False
    expected_value = expected.get_secret_value() if hasattr(expected, "get_secret_value") else str(expected)
    if not expected_value:
        return False
    return hmac.compare_digest(provided, expected_value)
