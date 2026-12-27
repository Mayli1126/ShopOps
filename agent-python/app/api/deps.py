"""FastAPI dependencies for `/api/agent/**` auth and DB sessions."""
from __future__ import annotations

from collections.abc import Iterator

from fastapi import Request
from sqlalchemy.orm import Session

from app.core.auth import (
    AuthenticatedUser,
    verify_access_token,
    verify_service_token,
)
from app.core.errors import AppError, ErrorCode


def bearer_token_from_request(request: Request) -> str:
    authorization = request.headers.get("authorization")
    if not authorization:
        raise AppError(ErrorCode.UNAUTHORIZED, "unauthorized", stage="auth")
    scheme, _, credentials = authorization.partition(" ")
    if scheme.lower() != "bearer" or not credentials.strip():
        raise AppError(ErrorCode.UNAUTHORIZED, "unauthorized", stage="auth")
    return credentials.strip()


_bearer_token = bearer_token_from_request


async def get_current_user(request: Request) -> AuthenticatedUser:
    """Validate a user access JWT; store authorization is checked via Java authz."""
    token = bearer_token_from_request(request)
    settings = request.app.state.settings
    key_provider = request.app.state.key_provider
    return await verify_access_token(token, settings, key_provider)


def require_service_token(request: Request) -> None:
    """Validate X-Service-Token for internal endpoints."""
    provided = request.headers.get("x-service-token")
    expected = request.app.state.settings.service_token
    if not verify_service_token(provided, expected):
        raise AppError(ErrorCode.UNAUTHORIZED, "unauthorized", stage="service_auth")


def get_db_session(request: Request) -> Iterator[Session]:
    session_factory = request.app.state.session_factory
    session = session_factory()
    try:
        yield session
    finally:
        session.close()
