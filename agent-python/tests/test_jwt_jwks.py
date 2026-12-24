from __future__ import annotations

import json
import time
import uuid
from pathlib import Path

import httpx
import jwt
import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from fastapi import Depends
from fastapi.testclient import TestClient

from app.api.deps import get_current_user, require_service_token
from app.core.auth import (
    AuthenticatedUser,
    verify_access_token,
    verify_service_token,
)
from app.core.errors import AppError, ErrorCode
from app.core.jwks import (
    JwksKeyProvider,
    KeyUnavailableError,
    PemKeyProvider,
    create_key_provider,
)
from app.factory import create_app
from tests.conftest import build_settings, make_token


def _write_public_key(tmp_path: Path, rsa_keypair) -> Path:
    path = tmp_path / "jwt-public.pem"
    path.write_bytes(rsa_keypair["public_pem"])
    return path


def _auth_app(tmp_path: Path, rsa_keypair):
    pub_path = _write_public_key(tmp_path, rsa_keypair)
    settings = build_settings(tmp_path, jwt_public_key_path=pub_path)
    app = create_app(settings, configure_logging=False)

    @app.get("/_test/me")
    async def me(user: AuthenticatedUser = Depends(get_current_user)):
        return {"user_id": user.user_id, "platform_role": user.platform_role}

    @app.get("/_test/internal")
    async def internal(_: None = Depends(require_service_token)):
        return {"ok": True}

    return app, settings


def test_valid_jwt_is_accepted(tmp_path: Path, rsa_keypair) -> None:
    app, _ = _auth_app(tmp_path, rsa_keypair)
    user_id = str(uuid.uuid4())
    token = make_token(rsa_keypair, sub=user_id)
    with TestClient(app) as client:
        response = client.get("/_test/me", headers={"Authorization": f"Bearer {token}"})
        assert response.status_code == 200
        assert response.json() == {"user_id": user_id, "platform_role": "OPS"}


def test_expired_wrong_signature_and_claims_are_rejected(tmp_path: Path, rsa_keypair) -> None:
    app, _ = _auth_app(tmp_path, rsa_keypair)
    expired = make_token(rsa_keypair, expires_in=-10)
    wrong_issuer = make_token(rsa_keypair, issuer="other")
    wrong_audience = make_token(rsa_keypair, audience="other-audience")

    other_private = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    other_pem = other_private.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.PKCS8,
        encryption_algorithm=serialization.NoEncryption(),
    )
    wrong_signature = jwt.encode(
        {
            "sub": str(uuid.uuid4()),
            "jti": str(uuid.uuid4()),
            "iss": "shopops",
            "aud": "shopops-api",
            "exp": int(time.time()) + 300,
        },
        other_pem,
        algorithm="RS256",
        headers={"kid": rsa_keypair["kid"]},
    )

    with TestClient(app) as client:
        for token in (expired, wrong_issuer, wrong_audience, wrong_signature):
            response = client.get("/_test/me", headers={"Authorization": f"Bearer {token}"})
            assert response.status_code == 401
            assert response.json()["code"] == "UNAUTHORIZED"
            assert token not in response.text

        missing = client.get("/_test/me")
        assert missing.status_code == 401
        assert missing.json()["code"] == "UNAUTHORIZED"

        malformed = client.get("/_test/me", headers={"Authorization": "Basic abc"})
        assert malformed.status_code == 401

        alg_none = jwt.encode(
            {
                "sub": str(uuid.uuid4()),
                "jti": str(uuid.uuid4()),
                "iss": "shopops",
                "aud": "shopops-api",
                "exp": int(time.time()) + 300,
            },
            key=None,
            algorithm="none",
        )
        response = client.get("/_test/me", headers={"Authorization": f"Bearer {alg_none}"})
        assert response.status_code == 401

        hs256 = jwt.encode(
            {
                "sub": str(uuid.uuid4()),
                "jti": str(uuid.uuid4()),
                "iss": "shopops",
                "aud": "shopops-api",
                "exp": int(time.time()) + 300,
            },
            key="hmac-secret",
            algorithm="HS256",
        )
        response = client.get("/_test/me", headers={"Authorization": f"Bearer {hs256}"})
        assert response.status_code == 401


def test_service_token_dependency_and_constant_time_helper(tmp_path: Path, rsa_keypair) -> None:
    app, _ = _auth_app(tmp_path, rsa_keypair)
    assert verify_service_token("test-service-token", "test-service-token")
    assert not verify_service_token("wrong", "test-service-token")
    assert not verify_service_token(None, "test-service-token")

    with TestClient(app) as client:
        ok = client.get("/_test/internal", headers={"X-Service-Token": "test-service-token"})
        assert ok.status_code == 200
        assert ok.json() == {"ok": True}
        denied = client.get("/_test/internal", headers={"X-Service-Token": "wrong"})
        assert denied.status_code == 401
        assert "test-service-token" not in denied.text


@pytest.mark.asyncio
async def test_pem_provider_missing_file_is_key_unavailable(tmp_path: Path, rsa_keypair) -> None:
    settings = build_settings(tmp_path, jwt_public_key_path=tmp_path / "missing.pem")
    provider = create_key_provider(settings)
    assert isinstance(provider, PemKeyProvider)
    with pytest.raises(KeyUnavailableError):
        await provider.get_signing_key(None)


@pytest.mark.asyncio
async def test_jwks_provider_unwraps_java_envelope_and_refreshes_unknown_kid(tmp_path: Path, rsa_keypair) -> None:
    jwk_doc = json.loads(jwt.algorithms.RSAAlgorithm.to_jwk(rsa_keypair["public_key"]))
    jwk_doc.update({"kid": rsa_keypair["kid"], "use": "sig", "alg": "RS256"})
    calls = {"count": 0}

    def handler(request: httpx.Request) -> httpx.Response:
        calls["count"] += 1
        return httpx.Response(
            200,
            json={"code": "OK", "message": "success", "data": {"keys": [jwk_doc]}, "trace_id": "t", "request_id": "r"},
        )

    transport = httpx.MockTransport(handler)
    async with httpx.AsyncClient(transport=transport) as client:
        provider = JwksKeyProvider("http://backend-java:8080/api/auth/jwks", client=client)
        settings = build_settings(
            tmp_path,
            jwt_public_key_path=None,
            jwt_jwks_url="http://backend-java:8080/api/auth/jwks",
        )
        token = make_token(rsa_keypair)
        user = await verify_access_token(token, settings, provider)
        assert user.user_id
        assert calls["count"] == 1

        user_again = await verify_access_token(token, settings, provider)
        assert user_again.user_id == user.user_id
        assert calls["count"] == 1

        bad_token = make_token(rsa_keypair, extra_headers={"kid": "missing-kid"})
        with pytest.raises(AppError) as exc_info:
            await verify_access_token(bad_token, settings, provider)
        assert exc_info.value.code == ErrorCode.UNAUTHORIZED
        assert calls["count"] == 2


@pytest.mark.asyncio
async def test_jwks_provider_accepts_raw_jwks_and_key_error_maps_to_500(tmp_path: Path, rsa_keypair) -> None:
    jwk_doc = json.loads(jwt.algorithms.RSAAlgorithm.to_jwk(rsa_keypair["public_key"]))
    jwk_doc.update({"kid": "raw-kid"})
    transport = httpx.MockTransport(lambda request: httpx.Response(200, json={"keys": [jwk_doc]}))
    async with httpx.AsyncClient(transport=transport) as client:
        provider = JwksKeyProvider("http://java/jwks", client=client)
        assert await provider.get_signing_key("raw-kid") is not None

    failing = httpx.MockTransport(lambda request: httpx.Response(503, text="down"))
    async with httpx.AsyncClient(transport=failing) as client:
        provider = JwksKeyProvider("http://java/jwks", client=client)
        settings = build_settings(
            tmp_path,
            jwt_public_key_path=None,
            jwt_jwks_url="http://java/jwks",
        )
        with pytest.raises(AppError) as exc_info:
            await verify_access_token(make_token(rsa_keypair), settings, provider)
        assert exc_info.value.code == ErrorCode.INTERNAL_ERROR
        assert exc_info.value.http_status == 500
