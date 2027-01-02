"""FastAPI application factory."""
from __future__ import annotations

from contextlib import asynccontextmanager
from typing import AsyncIterator

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware

from app import __version__
from app.api.errors import register_exception_handlers
from app.api.routes.health import router as health_router
from app.api.routes.eval import router as eval_router
from app.api.routes.knowledge import router as knowledge_router
from app.api.routes.mall_assistant import router as mall_assistant_router
from app.api.routes.memories import router as memories_router
from app.api.routes.runs import router as runs_router
from app.mcp.server import router as mcp_router
from app.core.config import ShopOpsSettings, get_settings
from app.core.jwks import create_key_provider
from app.db.session import create_db_engine, create_session_factory
from app.intent.recognizer import create_intent_recognizer
from app.model_gateway.factory import create_model_provider
from app.model_gateway.gateway import ModelGateway
from app.observability.logging import setup_logging
from app.observability.middleware import (
    RequestContextMiddleware,
    SecurityHeadersMiddleware,
)
from app.rag.embeddings import create_embedder
from app.rag.knowledge_service import KnowledgeService
from app.rag.qdrant import QdrantStore
from app.rag.reranker import create_reranker
from app.rag.vector_store import create_vector_store
from app.runtime.background import BackgroundRuntime
from app.skills.resolver import create_default_skill_resolver
from app.tools.java_client import create_java_client
from app.tools.registry import load_tool_registry


def create_app(
    settings: ShopOpsSettings | None = None,
    *,
    configure_logging: bool = True,
    start_background_tasks: bool | None = None,
) -> FastAPI:
    resolved_settings = settings or get_settings()
    if configure_logging:
        setup_logging(resolved_settings.log_level)
    if start_background_tasks is None:
        start_background_tasks = resolved_settings.shopops_env != "test"

    @asynccontextmanager
    async def lifespan(application: FastAPI) -> AsyncIterator[None]:
        background = getattr(application.state, "runtime_background", None)
        if background is not None and start_background_tasks:
            await background.start()
        try:
            yield
        finally:
            if background is not None:
                await background.stop()
            java_client = getattr(application.state, "java_client", None)
            if java_client is not None:
                await java_client.close()
            model_provider = getattr(application.state, "model_provider", None)
            close_model = getattr(model_provider, "close", None)
            if close_model is not None:
                await close_model()
            key_provider = getattr(application.state, "key_provider", None)
            if key_provider is not None:
                await key_provider.close()
            knowledge_service = getattr(application.state, "knowledge_service", None)
            if knowledge_service is not None:
                await knowledge_service.close()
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
    application.state.tool_registry = load_tool_registry(resolved_settings.tools_registry_dir)
    application.state.java_client = create_java_client(resolved_settings)
    application.state.qdrant = QdrantStore(resolved_settings)
    application.state.db_engine = create_db_engine(resolved_settings)
    application.state.session_factory = create_session_factory(application.state.db_engine)
    application.state.embedding_provider = create_embedder(resolved_settings)
    application.state.reranker = create_reranker(resolved_settings)
    application.state.vector_store = create_vector_store(
        resolved_settings, application.state.qdrant
    )
    application.state.knowledge_service = KnowledgeService(
        settings=resolved_settings,
        session_factory=application.state.session_factory,
        embedder=application.state.embedding_provider,
        reranker=application.state.reranker,
        vector_store=application.state.vector_store,
    )
    application.state.skill_resolver = create_default_skill_resolver(application.state.tool_registry)
    application.state.intent_recognizer = create_intent_recognizer(
        resolved_settings, embedder=application.state.embedding_provider
    )
    application.state.runtime_background = BackgroundRuntime(
        settings=resolved_settings,
        session_factory=application.state.session_factory,
        registry=application.state.tool_registry,
        java_client=application.state.java_client,
        model_gateway=application.state.model_gateway,
        knowledge_service=application.state.knowledge_service,
        skill_resolver=application.state.skill_resolver,
        intent_recognizer=application.state.intent_recognizer,
    )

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
    application.include_router(runs_router)
    application.include_router(knowledge_router)
    application.include_router(mall_assistant_router)
    application.include_router(memories_router)
    application.include_router(eval_router)
    application.include_router(mcp_router)
    return application
