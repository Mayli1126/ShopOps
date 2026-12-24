"""Model Gateway error types carrying call metadata."""
from __future__ import annotations

from app.core.errors import ErrorCode
from app.model_gateway.contracts import ModelCallMetadata


class ModelCallError(RuntimeError):
    def __init__(
        self,
        code: ErrorCode | str,
        message: str,
        *,
        metadata: ModelCallMetadata | None = None,
    ) -> None:
        resolved = ErrorCode(code)
        super().__init__(message)
        self.code = resolved
        self.metadata = metadata


class ModelTimeoutError(ModelCallError):
    def __init__(self, message: str = "model timeout", *, metadata: ModelCallMetadata | None = None) -> None:
        super().__init__(ErrorCode.MODEL_TIMEOUT, message, metadata=metadata)


class ModelFailedError(ModelCallError):
    def __init__(self, message: str = "model failed", *, metadata: ModelCallMetadata | None = None) -> None:
        super().__init__(ErrorCode.MODEL_FAILED, message, metadata=metadata)


class ModelFormatError(ModelCallError):
    def __init__(self, message: str = "model output format invalid", *, metadata: ModelCallMetadata | None = None) -> None:
        super().__init__(ErrorCode.MODEL_FORMAT, message, metadata=metadata)
