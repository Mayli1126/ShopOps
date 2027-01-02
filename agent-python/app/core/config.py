"""Application settings loaded exclusively from environment variables.

Secrets are held as ``SecretStr`` and configuration errors never echo values.
"""
from __future__ import annotations

from functools import lru_cache
from pathlib import Path
from typing import Any, Literal

from pydantic import Field, SecretStr, ValidationError, field_validator, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

AllowedEnv = Literal["dev", "test", "demo", "prod"]
ModelProviderName = Literal["fake", "openai_compatible"]

_PLACEHOLDER_PREFIXES = ("change-me", "replace-me")
_ALLOWED_LOG_LEVELS = {"DEBUG", "INFO", "WARNING", "ERROR", "CRITICAL"}


class SettingsError(RuntimeError):
    """Raised when environment configuration is missing or invalid.

    The message intentionally contains only field names and safe error types.
    """


class _EnvSettings(BaseSettings):
    model_config = SettingsConfigDict(
        extra="ignore",
        case_sensitive=False,
        env_file=None,
    )


def _empty_to_none(value: Any) -> Any:
    if isinstance(value, str) and value.strip() == "":
        return None
    return value


def _validate_mysql_url(value: str) -> None:
    if not value.startswith("mysql+pymysql://"):
        raise ValueError("must be a mysql+pymysql:// URL")


def _secret_non_empty(secret: SecretStr, field_name: str) -> None:
    if not secret.get_secret_value().strip():
        raise ValueError(f"{field_name} must not be empty")


def _is_placeholder(value: str) -> bool:
    lowered = value.strip().lower()
    return lowered.startswith(_PLACEHOLDER_PREFIXES)


class DatabaseSettings(_EnvSettings):
    """Minimal settings used by Alembic so migrations do not need app secrets."""

    shopops_agent_db_url: SecretStr

    @field_validator("shopops_agent_db_url")
    @classmethod
    def _validate_db_url(cls, value: SecretStr) -> SecretStr:
        _secret_non_empty(value, "shopops_agent_db_url")
        _validate_mysql_url(value.get_secret_value())
        return value

    @property
    def database_url(self) -> str:
        return self.shopops_agent_db_url.get_secret_value()


class ShopOpsSettings(_EnvSettings):
    """ShopOps Agent Harness configuration (§15.2) with safe defaults."""

    shopops_env: AllowedEnv
    shopops_demo_reset_enabled: bool = False

    shopops_agent_db_url: SecretStr

    jwt_issuer: str
    jwt_audience: str
    jwt_public_key_path: Path | None = None
    jwt_jwks_url: str | None = None
    service_token: SecretStr
    agent_token_encryption_key: SecretStr

    redis_url: SecretStr
    rabbitmq_url: SecretStr
    qdrant_url: str

    java_internal_base_url: str = "http://127.0.0.1:8080"
    java_internal_timeout_seconds: float = Field(default=10.0, gt=0)
    tools_registry_dir: Path | None = None

    agent_max_steps: int = Field(default=25, ge=1)
    agent_max_tool_calls: int = Field(default=40, ge=1)
    agent_max_tokens: int = Field(default=200000, ge=1)
    agent_max_cost_microcents: int = Field(default=5000000, ge=1)
    agent_loop_detection_threshold: int = Field(default=3, ge=1)
    agent_active_timeout_seconds: int = Field(default=1800, ge=1)
    agent_max_run_hours: int = Field(default=48, ge=1)
    agent_max_hitl_requests: int = Field(default=5, ge=0)
    delegation_ttl_hours: int = Field(default=48, ge=1)
    approval_expiry_hours: int = Field(default=24, ge=1, le=168)
    agent_worker_enabled: bool = True
    agent_worker_concurrency: int = Field(default=4, ge=1, le=32)
    agent_consumer_enabled: bool = True
    agent_scheduler_enabled: bool = True
    agent_worker_poll_interval_seconds: float = Field(default=0.5, gt=0)
    agent_consumer_reconnect_seconds: float = Field(default=2.0, gt=0)
    db_pool_size: int = Field(default=10, ge=2, le=64)
    db_max_overflow: int = Field(default=20, ge=0, le=128)
    rag_chunk_tokens: int = Field(default=600, ge=1)
    rag_chunk_overlap: int = Field(default=80, ge=0)
    rag_top_k: int = Field(default=8, ge=1)
    rag_rerank_top_n: int = Field(default=5, ge=1)
    rag_rrf_k: int = Field(default=60, ge=1)
    rag_min_rerank_score: float = 0.0
    rag_query_rewrite_enabled: bool = True
    rag_collection_name: str | None = None
    rag_vector_backend: Literal["memory", "qdrant"] | None = None
    huggingface_cache_dir: Path | None = None
    intent_high_threshold: float = Field(default=0.8, ge=0.0, le=1.0)
    intent_medium_threshold: float = Field(default=0.5, ge=0.0, le=1.0)
    intent_ambiguity_margin: float = Field(default=0.15, ge=0.0, le=1.0)
    intent_llm_enabled: bool = True
    agent_multi_enabled: bool = True
    agent_multi_confidence_threshold: float = Field(default=0.75, ge=0.0, le=1.0)

    model_provider: ModelProviderName = "fake"
    model_base_url: str | None = None
    model_api_key: SecretStr | None = None
    model_name: str | None = None
    fallback_model_name: str | None = None
    model_timeout_seconds: int = Field(default=60, ge=1)
    model_max_retries: int = Field(default=2, ge=0)
    model_pricing_json: str | None = None

    embedding_backend: Literal["fake", "local"] = "fake"
    embedding_model: str = "BAAI/bge-small-zh-v1.5"
    reranker_backend: Literal["fake", "local"] = "fake"
    reranker_model: str = "BAAI/bge-reranker-v2-m3"

    cors_allow_origins: str = ""
    log_level: str = "INFO"

    @field_validator(
        "jwt_public_key_path",
        "jwt_jwks_url",
        "tools_registry_dir",
        "rag_collection_name",
        "rag_vector_backend",
        "huggingface_cache_dir",
        "model_base_url",
        "model_api_key",
        "model_name",
        "fallback_model_name",
        "model_pricing_json",
        mode="before",
    )
    @classmethod
    def _normalize_optional(cls, value: Any) -> Any:
        return _empty_to_none(value)

    @field_validator("jwt_issuer", "jwt_audience", "qdrant_url", "java_internal_base_url")
    @classmethod
    def _non_empty_str(cls, value: str, info: Any) -> str:
        if not value.strip():
            raise ValueError(f"{info.field_name} must not be empty")
        return value.strip()

    @field_validator("log_level")
    @classmethod
    def _normalize_log_level(cls, value: str) -> str:
        normalized = value.strip().upper()
        if normalized not in _ALLOWED_LOG_LEVELS:
            raise ValueError("unsupported log level")
        return normalized

    @model_validator(mode="after")
    def _validate_consistency(self) -> "ShopOpsSettings":
        _secret_non_empty(self.shopops_agent_db_url, "shopops_agent_db_url")
        _validate_mysql_url(self.shopops_agent_db_url.get_secret_value())
        _secret_non_empty(self.service_token, "service_token")
        _secret_non_empty(self.agent_token_encryption_key, "agent_token_encryption_key")
        _secret_non_empty(self.redis_url, "redis_url")
        _secret_non_empty(self.rabbitmq_url, "rabbitmq_url")

        if self.shopops_env == "prod" and self.shopops_demo_reset_enabled:
            raise ValueError("demo reset is forbidden in prod")
        if self.shopops_env == "prod":
            for name, secret in (
                ("service_token", self.service_token),
                ("agent_token_encryption_key", self.agent_token_encryption_key),
                ("model_api_key", self.model_api_key),
            ):
                if secret is not None and _is_placeholder(secret.get_secret_value()):
                    raise ValueError(f"{name} uses a placeholder value in prod")

        if self.jwt_jwks_url is None and self.jwt_public_key_path is None:
            raise ValueError("either jwt_jwks_url or jwt_public_key_path is required")
        if self.jwt_jwks_url is not None and not self.jwt_jwks_url.startswith(("http://", "https://")):
            raise ValueError("jwt_jwks_url must be http(s)")
        if not self.java_internal_base_url.startswith(("http://", "https://")):
            raise ValueError("java_internal_base_url must be http(s)")
        if (
            self.shopops_env == "prod"
            and self.jwt_jwks_url is None
            and self.jwt_public_key_path is not None
            and not self.jwt_public_key_path.is_file()
        ):
            raise ValueError("jwt_public_key_path file is missing in prod")

        if self.rag_chunk_overlap >= self.rag_chunk_tokens:
            raise ValueError("rag_chunk_overlap must be smaller than rag_chunk_tokens")
        if self.intent_medium_threshold > self.intent_high_threshold:
            raise ValueError("intent_medium_threshold must not exceed intent_high_threshold")

        if self.model_provider == "openai_compatible":
            if self.model_base_url is None or not self.model_base_url.startswith(("http://", "https://")):
                raise ValueError("model_base_url is required for openai_compatible provider")
            if self.model_api_key is None:
                raise ValueError("model_api_key is required for openai_compatible provider")
            _secret_non_empty(self.model_api_key, "model_api_key")
            if self.model_name is None or not self.model_name.strip():
                raise ValueError("model_name is required for openai_compatible provider")
        return self

    @property
    def database_url(self) -> str:
        return self.shopops_agent_db_url.get_secret_value()

    @property
    def is_prod(self) -> bool:
        return self.shopops_env == "prod"

    @property
    def cors_origins(self) -> list[str]:
        return [origin.strip() for origin in self.cors_allow_origins.split(",") if origin.strip()]

    @property
    def resolved_rag_vector_backend(self) -> str:
        if self.rag_vector_backend:
            return self.rag_vector_backend
        return "memory" if self.embedding_backend == "fake" else "qdrant"


def _format_validation_error(exc: ValidationError) -> str:
    parts: list[str] = []
    for err in exc.errors():
        location = ".".join(str(piece) for piece in err.get("loc", ())) or "settings"
        parts.append(f"{location}: {err.get('type', 'invalid')}")
    return "invalid configuration: " + ", ".join(parts)


def load_settings() -> ShopOpsSettings:
    try:
        return ShopOpsSettings()
    except ValidationError as exc:
        raise SettingsError(_format_validation_error(exc)) from None


@lru_cache(maxsize=1)
def get_settings() -> ShopOpsSettings:
    return load_settings()


def clear_settings_cache() -> None:
    get_settings.cache_clear()


def load_database_settings() -> DatabaseSettings:
    try:
        return DatabaseSettings()
    except ValidationError as exc:
        raise SettingsError(_format_validation_error(exc)) from None
