"""JWT public key sources: local PEM and Java JWKS endpoint."""
from __future__ import annotations

import time
from pathlib import Path
from typing import Any, Protocol

import httpx
import jwt
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.rsa import RSAPublicKey

from app.core.config import ShopOpsSettings


class KeyUnavailableError(RuntimeError):
    """The configured verification key source could not be loaded."""


class SigningKeyNotFoundError(RuntimeError):
    """A token referenced a kid that is not present in the key source."""


class KeyProvider(Protocol):
    async def get_signing_key(self, kid: str | None) -> RSAPublicKey: ...

    async def close(self) -> None: ...


def _as_rsa_public_key(key: Any) -> RSAPublicKey:
    if not isinstance(key, RSAPublicKey):
        raise KeyUnavailableError("verification key is not RSA")
    return key


class PemKeyProvider:
    """Load an RSA public key from JWT_PUBLIC_KEY_PATH on first use."""

    def __init__(self, path: Path) -> None:
        self._path = path
        self._key: RSAPublicKey | None = None

    async def get_signing_key(self, kid: str | None) -> RSAPublicKey:
        if self._key is None:
            try:
                data = self._path.read_bytes()
                loaded = serialization.load_pem_public_key(data)
            except Exception as exc:
                raise KeyUnavailableError("public key file could not be loaded") from exc
            self._key = _as_rsa_public_key(loaded)
        return self._key

    async def close(self) -> None:
        return None


class JwksKeyProvider:
    """Fetch and cache RSA public keys from Java's /api/auth/jwks endpoint.

    Java wraps the JWKS in the standard SuccessEnvelope: ``{"code":"OK","data":{"keys":[...]}}``.
    Raw ``{"keys":[...]}`` is accepted as well for standard JWKS compatibility.
    """

    def __init__(
        self,
        url: str,
        *,
        cache_ttl_seconds: float = 300.0,
        client: httpx.AsyncClient | None = None,
    ) -> None:
        self._url = url
        self._cache_ttl_seconds = cache_ttl_seconds
        self._client = client
        self._owns_client = client is None
        self._keys: dict[str, RSAPublicKey] = {}
        self._unkeyed: RSAPublicKey | None = None
        self._fetched_at: float | None = None

    def _get_client(self) -> httpx.AsyncClient:
        if self._client is None:
            self._client = httpx.AsyncClient(timeout=5.0)
        return self._client

    async def _refresh(self) -> None:
        client = self._get_client()
        try:
            response = await client.get(self._url)
            response.raise_for_status()
            document = response.json()
        except Exception as exc:
            raise KeyUnavailableError("JWKS endpoint unavailable") from exc

        keys_list: Any = None
        if isinstance(document, dict):
            if isinstance(document.get("keys"), list):
                keys_list = document["keys"]
            elif isinstance(document.get("data"), dict) and isinstance(document["data"].get("keys"), list):
                keys_list = document["data"]["keys"]
        if not isinstance(keys_list, list):
            raise KeyUnavailableError("JWKS response has no keys")

        parsed: dict[str, RSAPublicKey] = {}
        unkeyed: RSAPublicKey | None = None
        for item in keys_list:
            if not isinstance(item, dict):
                continue
            if item.get("kty") != "RSA":
                continue
            try:
                key = _as_rsa_public_key(jwt.PyJWK(item).key)
            except Exception as exc:
                raise KeyUnavailableError("JWKS contains an invalid RSA key") from exc
            kid = item.get("kid")
            if isinstance(kid, str) and kid:
                parsed[kid] = key
            else:
                unkeyed = key
        if not parsed and unkeyed is None:
            raise KeyUnavailableError("JWKS has no usable RSA keys")
        self._keys = parsed
        self._unkeyed = unkeyed
        self._fetched_at = time.monotonic()

    async def _ensure_loaded(self, *, force: bool = False) -> None:
        fresh = (
            not force
            and self._fetched_at is not None
            and (time.monotonic() - self._fetched_at) < self._cache_ttl_seconds
        )
        if not fresh:
            await self._refresh()

    async def get_signing_key(self, kid: str | None) -> RSAPublicKey:
        await self._ensure_loaded()
        if kid is None:
            if self._unkeyed is not None:
                return self._unkeyed
            if len(self._keys) == 1:
                return next(iter(self._keys.values()))
            raise SigningKeyNotFoundError("token has no kid")

        key = self._keys.get(kid)
        if key is None:
            await self._ensure_loaded(force=True)
            key = self._keys.get(kid)
        if key is None:
            raise SigningKeyNotFoundError("unknown signing key")
        return key

    async def close(self) -> None:
        if self._owns_client and self._client is not None:
            await self._client.aclose()
            self._client = None


def create_key_provider(settings: ShopOpsSettings) -> KeyProvider:
    if settings.jwt_jwks_url:
        return JwksKeyProvider(settings.jwt_jwks_url)
    if settings.jwt_public_key_path is not None:
        return PemKeyProvider(settings.jwt_public_key_path)
    raise KeyUnavailableError("no JWT verification key source configured")
