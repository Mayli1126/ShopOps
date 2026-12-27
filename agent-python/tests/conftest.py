"""Shared pytest fixtures for the T03 Python Harness skeleton."""
from __future__ import annotations

import os
import subprocess
import sys
import uuid
from collections.abc import Iterator
from pathlib import Path
from typing import Any

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from sqlalchemy import create_engine, inspect, text
from sqlalchemy.engine import Engine
from sqlalchemy.orm import Session, sessionmaker

from app.core.config import ShopOpsSettings
from app.db.session import create_session_factory

TEST_DB_URL = "mysql+pymysql://shopops_python:test-password@127.0.0.1:3306/shopops_agent?charset=utf8mb4"


def build_settings(tmp_path: Path, **overrides: Any) -> ShopOpsSettings:
    values: dict[str, Any] = {
        "shopops_env": "test",
        "shopops_demo_reset_enabled": False,
        "shopops_agent_db_url": TEST_DB_URL,
        "jwt_issuer": "shopops",
        "jwt_audience": "shopops-api",
        "jwt_public_key_path": tmp_path / "jwt-public.pem",
        "jwt_jwks_url": None,
        "service_token": "test-service-token",
        "agent_token_encryption_key": "test-encryption-key",
        "redis_url": "redis://127.0.0.1:6379/0",
        "rabbitmq_url": "amqp://shopops:test-password@127.0.0.1:5672/%2f",
        "qdrant_url": "http://127.0.0.1:6333",
        "model_provider": "fake",
        "model_base_url": None,
        "model_api_key": None,
        "model_name": None,
        "fallback_model_name": None,
        "model_timeout_seconds": 60,
        "model_max_retries": 2,
        "embedding_backend": "local",
        "embedding_model": "BAAI/bge-small-zh-v1.5",
        "reranker_model": "BAAI/bge-reranker-base",
        "cors_allow_origins": "",
        "log_level": "INFO",
    }
    values.update(overrides)
    return ShopOpsSettings(**values)


@pytest.fixture
def settings(tmp_path: Path) -> ShopOpsSettings:
    return build_settings(tmp_path)


@pytest.fixture(scope="session")
def rsa_keypair() -> dict[str, Any]:
    private_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    public_key = private_key.public_key()
    private_pem = private_key.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.PKCS8,
        encryption_algorithm=serialization.NoEncryption(),
    )
    public_pem = public_key.public_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PublicFormat.SubjectPublicKeyInfo,
    )
    return {
        "private_key": private_key,
        "public_key": public_key,
        "private_pem": private_pem,
        "public_pem": public_pem,
        "kid": "test-kid-1",
    }


def make_token(
    rsa_keypair: dict[str, Any],
    *,
    sub: str | None = None,
    jti: str | None = None,
    issuer: str = "shopops",
    audience: str = "shopops-api",
    expires_in: int = 300,
    platform_role: str | None = "OPS",
    extra_headers: dict[str, Any] | None = None,
) -> str:
    import time

    import jwt

    payload: dict[str, Any] = {
        "sub": sub or str(uuid.uuid4()),
        "jti": jti or str(uuid.uuid4()),
        "iss": issuer,
        "aud": audience,
        "iat": int(time.time()),
        "exp": int(time.time()) + expires_in,
    }
    if platform_role is not None:
        payload["platform_role"] = platform_role
    headers = {"kid": rsa_keypair["kid"]}
    if extra_headers:
        headers.update(extra_headers)
    return jwt.encode(payload, rsa_keypair["private_pem"], algorithm="RS256", headers=headers)


RUNTIME_TABLES = (
    "agent_runs",
    "agent_run_credentials",
    "agent_model_calls",
    "agent_tool_calls",
    "agent_checkpoints",
    "agent_run_waits",
    "agent_run_events",
    "agent_memories",
    "knowledge_documents",
    "knowledge_chunks",
    "knowledge_ingest_jobs",
    "eval_cases",
    "eval_runs",
    "eval_results",
    "prompt_versions",
)


def _can_connect(url: str) -> bool:
    engine = None
    try:
        engine = create_engine(url, pool_pre_ping=True, connect_args={"connect_timeout": 2})
        with engine.connect() as connection:
            connection.execute(text("SELECT 1"))
        return True
    except Exception:
        return False
    finally:
        if engine is not None:
            engine.dispose()


def _ensure_schema(url: str) -> None:
    engine = create_engine(url, future=True)
    try:
        with engine.connect() as connection:
            existing = set(inspect(connection).get_table_names())
        if not set(RUNTIME_TABLES).issubset(existing) or "alembic_version" not in existing:
            env = os.environ.copy()
            env["SHOPOPS_AGENT_DB_URL"] = url
            result = subprocess.run(
                [sys.executable, "-m", "alembic", "upgrade", "head"],
                cwd=Path(__file__).resolve().parents[1],
                env=env,
                capture_output=True,
                text=True,
            )
            assert result.returncode == 0, result.stderr
    finally:
        engine.dispose()


@pytest.fixture(scope="session")
def runtime_db_url() -> Iterator[str]:
    candidates = [
        os.environ.get("SHOPOPS_TEST_MYSQL_URL"),
        os.environ.get("SHOPOPS_AGENT_DB_URL"),
        "mysql+pymysql://shopops_python:change-me-python-db-password@127.0.0.1:3306/shopops_agent?charset=utf8mb4",
    ]
    for candidate in candidates:
        if candidate and _can_connect(candidate):
            _ensure_schema(candidate)
            yield candidate
            return
    from testcontainers.mysql import MySqlContainer

    with MySqlContainer(
        "mysql:8.0",
        username="test",
        password="test",
        dbname="shopops_agent",
        root_password="test",
    ) as mysql:
        url = mysql.get_connection_url()
        separator = "&" if "?" in url else "?"
        if "charset=" not in url:
            url = f"{url}{separator}charset=utf8mb4"
        _ensure_schema(url)
        yield url


@pytest.fixture(scope="session")
def runtime_engine(runtime_db_url: str) -> Iterator[Engine]:
    engine = create_engine(runtime_db_url, pool_pre_ping=True, future=True)
    yield engine
    engine.dispose()


def _clear_runtime_tables(engine: Engine) -> None:
    with engine.begin() as connection:
        for table in RUNTIME_TABLES:
            connection.execute(text(f"DELETE FROM `{table}`"))


@pytest.fixture
def db_engine(runtime_engine: Engine) -> Iterator[Engine]:
    _clear_runtime_tables(runtime_engine)
    yield runtime_engine
    _clear_runtime_tables(runtime_engine)


@pytest.fixture
def db_session_factory(db_engine: Engine) -> sessionmaker[Session]:
    return create_session_factory(db_engine)


@pytest.fixture
def runtime_settings(tmp_path: Path, runtime_db_url: str, rsa_keypair: dict[str, Any]) -> ShopOpsSettings:
    public_key = tmp_path / "jwt-public.pem"
    public_key.write_bytes(rsa_keypair["public_pem"])
    return build_settings(
        tmp_path,
        shopops_agent_db_url=runtime_db_url,
        jwt_public_key_path=public_key,
    )
