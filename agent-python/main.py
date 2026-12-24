"""T01 minimal FastAPI placeholder for the ShopOps Agent Harness.

T03 replaces this with the real FastAPI/Eval/Alembic/Agent skeleton.
"""
from __future__ import annotations

import os

from fastapi import FastAPI
from fastapi.responses import JSONResponse

app = FastAPI(
    title="ShopOps Agent Harness (T01 placeholder)",
    version="0.1.0",
)

SERVICE = "agent-python"


@app.get("/health")
def health() -> dict[str, object]:
    return {
        "status": "ok",
        "service": SERVICE,
        "env": os.getenv("SHOPOPS_ENV", "dev"),
        "placeholder": True,
    }


@app.get("/api/agent/health")
def api_agent_health() -> dict[str, object]:
    """Route-smoke endpoint used only by the T01 Nginx /api/agent placeholder check."""
    return {
        "status": "ok",
        "service": SERVICE,
        "route": "/api/agent",
        "placeholder": True,
    }


@app.get("/")
def root() -> JSONResponse:
    return JSONResponse(
        {
            "service": SERVICE,
            "status": "ok",
            "message": "ShopOps Agent Harness T01 placeholder",
        }
    )
