"""Model provider factory controlled by MODEL_PROVIDER."""
from __future__ import annotations

from app.core.config import ShopOpsSettings
from app.model_gateway.contracts import ModelProvider
from app.model_gateway.fake import FakeModelProvider
from app.model_gateway.openai_compatible import create_openai_compatible_provider


class ModelProviderNotImplementedError(RuntimeError):
    pass


def create_model_provider(settings: ShopOpsSettings) -> ModelProvider:
    if settings.model_provider == "fake":
        return FakeModelProvider(model_name="fake-model")
    if settings.model_provider == "openai_compatible":
        return create_openai_compatible_provider(settings)
    raise ModelProviderNotImplementedError(f"unsupported model provider: {settings.model_provider}")
