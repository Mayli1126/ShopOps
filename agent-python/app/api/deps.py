"""FastAPI dependencies for `/api/agent/**` authentication skeletons."""
from __future__ import annotations

from fastapi import Request

from app.core.auth import (
    AuthenticatedUser,
    verify_access_token,
    verify_service_token,
)
from app.core.errors import AppError, ErrorCode


def _bearer_token(request: Request) -> str:
    authorization = request.headers.get("authorization")
    if not authorization:
        raise AppError(ErrorCode.UNAUTHORIZED, "unauthorized", stage="auth")
    scheme, _, credentials = authorization.partition(" ")
    if scheme.lower() != "bearer" or not credentials.strip():
        raise AppError(ErrorCode.UNAUTHORIZED, "unauthorized", stage="auth")
    return credentials.strip()


async def get_current_user(request: Request) -> AuthenticatedUser:
    """Validate a user access JWT; store authorization is checked by Java later."""
    token = _bearer_token(request)
    settings = request.app.state.settings
    key_provider = request.app.state.key_provider
    return await verify_access_token(token, settings, key_provider)


def require_service_token(request: Request) -> None:
    """Validate X-Service-Token for internal endpoints (not mounted in T03)."""
    provided = request.headers.get("x-service-token")
    expected = request.app.state.settings.service_token
    if not verify_service_token(provided, expected):
        raise AppError(ErrorCode.UNAUTHORIZED, "unauthorized", stage="service_auth")
