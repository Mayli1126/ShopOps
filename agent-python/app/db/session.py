"""SQLAlchemy engine and session factory for `shopops_agent`."""
from __future__ import annotations

from sqlalchemy import create_engine
from sqlalchemy.engine import Engine
from sqlalchemy.orm import Session, sessionmaker

from app.core.config import ShopOpsSettings


def create_db_engine(settings: ShopOpsSettings) -> Engine:
    return create_engine(
        settings.database_url,
        pool_pre_ping=True,
        pool_recycle=3600,
        pool_size=int(getattr(settings, "db_pool_size", 10)),
        max_overflow=int(getattr(settings, "db_max_overflow", 20)),
        future=True,
    )


def create_session_factory(engine: Engine) -> sessionmaker[Session]:
    return sessionmaker(bind=engine, autoflush=False, expire_on_commit=False, class_=Session)
