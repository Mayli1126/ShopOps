"""Shared pytest fixtures for the T03 Python Harness skeleton."""
from __future__ import annotations

import uuid
from pathlib import Path
from typing import Any

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa

from app.core.config import ShopOpsSettings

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
