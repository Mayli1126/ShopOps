from __future__ import annotations

from pathlib import Path

import pytest
from pydantic import ValidationError

from app.core.config import ShopOpsSettings, SettingsError, load_settings
from tests.conftest import build_settings

ENV_KEYS = [
    "SHOPOPS_ENV",
    "SHOPOPS_DEMO_RESET_ENABLED",
    "SHOPOPS_AGENT_DB_URL",
    "JWT_ISSUER",
    "JWT_AUDIENCE",
    "JWT_PUBLIC_KEY_PATH",
    "JWT_JWKS_URL",
    "SERVICE_TOKEN",
    "AGENT_TOKEN_ENCRYPTION_KEY",
    "REDIS_URL",
    "RABBITMQ_URL",
    "QDRANT_URL",
    "MODEL_PROVIDER",
    "MODEL_BASE_URL",
    "MODEL_API_KEY",
    "MODEL_NAME",
    "FALLBACK_MODEL_NAME",
    "MODEL_TIMEOUT_SECONDS",
    "MODEL_MAX_RETRIES",
    "EMBEDDING_BACKEND",
    "EMBEDDING_MODEL",
    "RERANKER_MODEL",
    "CORS_ALLOW_ORIGINS",
    "LOG_LEVEL",
]

VALID_ENV = {
    "SHOPOPS_ENV": "test",
    "SHOPOPS_DEMO_RESET_ENABLED": "false",
    "SHOPOPS_AGENT_DB_URL": "mysql+pymysql://u:secret-db-pass@localhost:3306/shopops_agent",
    "JWT_ISSUER": "shopops",
    "JWT_AUDIENCE": "shopops-api",
    "JWT_PUBLIC_KEY_PATH": "C:/temp/jwt-public.pem",
    "SERVICE_TOKEN": "env-service-secret",
    "AGENT_TOKEN_ENCRYPTION_KEY": "env-encryption-secret",
    "REDIS_URL": "redis://localhost:6379/0",
    "RABBITMQ_URL": "amqp://guest:guest@localhost:5672/%2f",
    "QDRANT_URL": "http://localhost:6333",
    "MODEL_PROVIDER": "fake",
    "LOG_LEVEL": "info",
    "CORS_ALLOW_ORIGINS": "http://localhost, http://127.0.0.1:5173",
}


def _set_env(monkeypatch: pytest.MonkeyPatch, values: dict[str, str]) -> None:
    for key in ENV_KEYS:
        monkeypatch.delenv(key, raising=False)
    for key, value in values.items():
        monkeypatch.setenv(key, value)


def test_valid_settings_load_and_redact_secrets(tmp_path: Path) -> None:
    settings = build_settings(
        tmp_path,
        log_level="debug",
        cors_allow_origins="http://localhost, http://127.0.0.1:5173",
    )
    assert settings.shopops_env == "test"
    assert settings.database_url.startswith("mysql+pymysql://")
    assert settings.log_level == "DEBUG"
    assert settings.cors_origins == ["http://localhost", "http://127.0.0.1:5173"]
    rendered = repr(settings) + str(settings) + settings.model_dump_json()
    assert "test-service-token" not in rendered
    assert "test-encryption-key" not in rendered
    assert "test-password" not in rendered


def test_missing_required_env_fails_without_leaking_secret(monkeypatch: pytest.MonkeyPatch) -> None:
    values = dict(VALID_ENV)
    values.pop("SHOPOPS_AGENT_DB_URL")
    _set_env(monkeypatch, values)
    with pytest.raises(SettingsError) as exc_info:
        load_settings()
    message = str(exc_info.value)
    assert "shopops_agent_db_url" in message
    assert "env-service-secret" not in message
    assert "env-encryption-secret" not in message


def test_invalid_db_dialect_fails(tmp_path: Path) -> None:
    with pytest.raises(ValidationError):
        build_settings(tmp_path, shopops_agent_db_url="postgresql://u:p@localhost/db")


def test_demo_reset_forbidden_in_prod(tmp_path: Path) -> None:
    with pytest.raises(ValidationError):
        build_settings(
            tmp_path,
            shopops_env="prod",
            shopops_demo_reset_enabled=True,
        )


def test_jwt_key_source_required(tmp_path: Path) -> None:
    with pytest.raises(ValidationError):
        build_settings(tmp_path, jwt_public_key_path=None, jwt_jwks_url=None)


def test_jwks_url_is_accepted_without_pem(tmp_path: Path) -> None:
    settings = build_settings(
        tmp_path,
        jwt_public_key_path=None,
        jwt_jwks_url="http://backend-java:8080/api/auth/jwks",
    )
    assert settings.jwt_public_key_path is None
    assert settings.jwt_jwks_url == "http://backend-java:8080/api/auth/jwks"


def test_real_provider_requires_model_fields(tmp_path: Path) -> None:
    with pytest.raises(ValidationError):
        build_settings(tmp_path, model_provider="openai_compatible")
    settings = build_settings(
        tmp_path,
        model_provider="openai_compatible",
        model_base_url="https://model.example.test/v1",
        model_api_key="test-model-key",
        model_name="example-model",
    )
    assert settings.model_provider == "openai_compatible"


def test_fake_provider_allows_missing_model_credentials(tmp_path: Path) -> None:
    settings = build_settings(tmp_path, model_provider="fake", model_api_key=None)
    assert settings.model_name is None


def test_prod_rejects_placeholder_secrets(tmp_path: Path) -> None:
    public_key = tmp_path / "jwt-public.pem"
    public_key.write_text("placeholder test file", encoding="utf-8")
    with pytest.raises(ValidationError):
        build_settings(
            tmp_path,
            shopops_env="prod",
            jwt_public_key_path=public_key,
            service_token="change-me-service-token-replace-before-use",
        )
