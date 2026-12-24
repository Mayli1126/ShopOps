from __future__ import annotations

from pathlib import Path

from fastapi import Query, Request
from fastapi.testclient import TestClient

from app.core.errors import AppError, ErrorCode
from app.factory import create_app
from app.schemas.envelope import success_response
from tests.conftest import build_settings


def _build_app(tmp_path: Path, **overrides):
    app = create_app(build_settings(tmp_path, **overrides), configure_logging=False)

    @app.get("/_test/ok")
    async def ok(request: Request):
        return success_response(request, {"value": 1})

    @app.get("/_test/unauthorized")
    async def unauthorized():
        raise AppError(ErrorCode.UNAUTHORIZED, "unauthorized", stage="test")

    @app.get("/_test/validate")
    async def validate(secret_input: str = Query(..., min_length=20)):
        return {"value": secret_input}

    @app.get("/_test/unhandled")
    async def unhandled():
        raise RuntimeError("super secret exception detail")

    return app


def test_success_envelope_and_ids_match_headers(tmp_path: Path) -> None:
    app = _build_app(tmp_path)
    with TestClient(app) as client:
        response = client.get("/_test/ok", headers={"X-Trace-Id": "12345678-1234-4234-8234-123456789abc"})
        assert response.status_code == 200
        body = response.json()
        assert set(body) == {"code", "message", "data", "trace_id", "request_id"}
        assert body["code"] == "OK"
        assert body["message"] == "success"
        assert body["data"] == {"value": 1}
        assert body["trace_id"] == response.headers["x-trace-id"]
        assert body["request_id"] == response.headers["x-request-id"]


def test_app_error_returns_unified_error_without_stack(tmp_path: Path) -> None:
    app = _build_app(tmp_path)
    with TestClient(app) as client:
        response = client.get("/_test/unauthorized")
        assert response.status_code == 401
        body = response.json()
        assert set(body) == {"code", "message", "details", "trace_id", "request_id"}
        assert body["code"] == "UNAUTHORIZED"
        assert "Traceback" not in response.text
        assert "File \"" not in response.text


def test_validation_error_uses_400_and_does_not_echo_input(tmp_path: Path) -> None:
    app = _build_app(tmp_path)
    with TestClient(app) as client:
        response = client.get("/_test/validate?secret_input=s3cr3t-value")
        assert response.status_code == 400
        body = response.json()
        assert body["code"] == "VALIDATION_ERROR"
        assert "s3cr3t-value" not in response.text
        assert body["details"]["errors"]


def test_unhandled_error_returns_500_without_stack_or_detail(tmp_path: Path) -> None:
    app = _build_app(tmp_path)
    with TestClient(app) as client:
        response = client.get("/_test/unhandled")
        assert response.status_code == 500
        body = response.json()
        assert body["code"] == "INTERNAL_ERROR"
        assert body["message"] == "internal error"
        assert "super secret exception detail" not in response.text
        assert "Traceback" not in response.text
        assert response.headers["x-trace-id"] == body["trace_id"]
        assert response.headers["x-request-id"] == body["request_id"]
        assert response.headers["x-content-type-options"] == "nosniff"


def test_not_found_and_method_not_allowed(tmp_path: Path) -> None:
    app = _build_app(tmp_path)
    with TestClient(app) as client:
        missing = client.get("/_test/does-not-exist")
        assert missing.status_code == 404
        assert missing.json()["code"] == "NOT_FOUND"

        method = client.post("/_test/ok")
        assert method.status_code == 405
        body = method.json()
        assert body["code"] == "VALIDATION_ERROR"
        assert body["details"] == {"reason": "method_not_allowed"}


def test_cors_preflight_when_origin_configured(tmp_path: Path) -> None:
    app = _build_app(tmp_path, cors_allow_origins="http://localhost")
    with TestClient(app) as client:
        response = client.options(
            "/health",
            headers={
                "Origin": "http://localhost",
                "Access-Control-Request-Method": "GET",
            },
        )
        assert response.status_code == 200
        assert response.headers["access-control-allow-origin"] == "http://localhost"
        assert response.headers["x-content-type-options"] == "nosniff"
