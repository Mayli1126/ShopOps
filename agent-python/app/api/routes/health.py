"""Operational health endpoints (raw JSON, not business envelopes)."""
from __future__ import annotations

from fastapi import APIRouter, Request
from fastapi.responses import JSONResponse

from app import __version__

router = APIRouter()


def _health_payload(request: Request) -> dict[str, str]:
    settings = request.app.state.settings
    return {
        "status": "ok",
        "service": "agent-python",
        "version": __version__,
        "env": settings.shopops_env,
    }


@router.get("/health", include_in_schema=False)
async def health(request: Request) -> JSONResponse:
    return JSONResponse(content=_health_payload(request))


@router.get("/api/agent/health", include_in_schema=False)
async def api_agent_health(request: Request) -> JSONResponse:
    """Gateway route smoke endpoint kept for T01 Nginx and healthcheck compatibility."""
    return JSONResponse(content=_health_payload(request))
