"""FastAPI application factory."""
from __future__ import annotations

from contextlib import asynccontextmanager
from typing import AsyncIterator

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware

from app import __version__
from app.api.errors import register_exception_handlers
from app.api.routes.health import router as health_router
from app.core.config import ShopOpsSettings, get_settings
from app.core.jwks import create_key_provider
from app.db.session import create_db_engine, create_session_factory
from app.model_gateway.factory import create_model_provider
from app.model_gateway.gateway import ModelGateway
from app.observability.logging import setup_logging
from app.observability.middleware import (
    RequestContextMiddleware,
    SecurityHeadersMiddleware,
)
from app.rag.qdrant import QdrantStore


def create_app(
    settings: ShopOpsSettings | None = None,
    *,
    configure_logging: bool = True,
) -> FastAPI:
    resolved_settings = settings or get_settings()
    if configure_logging:
        setup_logging(resolved_settings.log_level)

    @asynccontextmanager
    async def lifespan(application: FastAPI) -> AsyncIterator[None]:
        try:
            yield
        finally:
            key_provider = getattr(application.state, "key_provider", None)
            if key_provider is not None:
                await key_provider.close()
            qdrant_store = getattr(application.state, "qdrant", None)
            if qdrant_store is not None:
                await qdrant_store.close()
            engine = getattr(application.state, "db_engine", None)
            if engine is not None:
                engine.dispose()

    application = FastAPI(
        title="ShopOps Python Agent API",
        version=__version__,
        lifespan=lifespan,
    )
    application.state.settings = resolved_settings
    application.state.key_provider = create_key_provider(resolved_settings)
    application.state.model_provider = create_model_provider(resolved_settings)
    application.state.model_gateway = ModelGateway(application.state.model_provider)
    application.state.qdrant = QdrantStore(resolved_settings)
    application.state.db_engine = create_db_engine(resolved_settings)
    application.state.session_factory = create_session_factory(application.state.db_engine)

    register_exception_handlers(application)

    origins = resolved_settings.cors_origins
    if origins:
        application.add_middleware(
            CORSMiddleware,
            allow_origins=origins,
            allow_credentials=False,
            allow_methods=["GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"],
            allow_headers=[
                "Authorization",
                "Content-Type",
                "Idempotency-Key",
                "X-Store-Id",
                "X-Trace-Id",
                "X-Request-Id",
                "Last-Event-ID",
            ],
            expose_headers=["X-Trace-Id", "X-Request-Id"],
        )
    application.add_middleware(SecurityHeadersMiddleware)
    application.add_middleware(RequestContextMiddleware)

    application.include_router(health_router)
    return application
