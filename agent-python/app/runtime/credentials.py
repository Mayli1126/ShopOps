"""Run-level delegation token encryption at rest (never logged or returned)."""
from __future__ import annotations

import base64
import hashlib

from cryptography.fernet import Fernet, InvalidToken

from app.core.errors import AppError, ErrorCode


class CredentialDecryptionError(AppError):
    def __init__(self) -> None:
        super().__init__(ErrorCode.INTERNAL_ERROR, "run credential could not be decrypted", stage="credentials")


class TokenCipher:
    """Fernet wrapper deriving a stable 32-byte key from AGENT_TOKEN_ENCRYPTION_KEY."""

    def __init__(self, secret: str) -> None:
        material = secret.encode("utf-8")
        key = base64.urlsafe_b64encode(hashlib.sha256(material).digest())
        self._fernet = Fernet(key)

    def encrypt(self, token: str) -> bytes:
        if not token:
            raise ValueError("delegation token must not be empty")
        return self._fernet.encrypt(token.encode("utf-8"))

    def decrypt(self, ciphertext: bytes) -> str:
        try:
            return self._fernet.decrypt(bytes(ciphertext)).decode("utf-8")
        except (InvalidToken, ValueError, TypeError) as exc:
            raise CredentialDecryptionError() from exc


def token_cipher_from_settings(settings: object) -> TokenCipher:
    secret = getattr(settings, "agent_token_encryption_key")
    value = secret.get_secret_value() if hasattr(secret, "get_secret_value") else str(secret)
    return TokenCipher(value)
