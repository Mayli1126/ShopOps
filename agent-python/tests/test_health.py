from __future__ import annotations

import uuid
from pathlib import Path

from fastapi.testclient import TestClient

from app import __version__
from app.factory import create_app
from tests.conftest import build_settings


def _client(tmp_path: Path) -> TestClient:
    app = create_app(build_settings(tmp_path), configure_logging=False)
    return TestClient(app)


def test_health_endpoints_return_raw_operational_json(tmp_path: Path) -> None:
    with _client(tmp_path) as client:
        for path in ("/health", "/api/agent/health"):
            response = client.get(path)
            assert response.status_code == 200
            body = response.json()
            assert body == {
                "status": "ok",
                "service": "agent-python",
                "version": __version__,
                "env": "test",
            }
            assert '"status":"ok"' in response.text
            assert "test-service-token" not in response.text
            assert "test-password" not in response.text


def test_correlation_headers_pass_through_and_generate(tmp_path: Path) -> None:
    trace_id = str(uuid.uuid4())
    request_id = str(uuid.uuid4())
    with _client(tmp_path) as client:
        response = client.get(
            "/health",
            headers={"X-Trace-Id": trace_id, "X-Request-Id": request_id},
        )
        assert response.headers["x-trace-id"] == trace_id
        assert response.headers["x-request-id"] == request_id

        generated = client.get("/health", headers={"X-Trace-Id": "not-a-uuid", "X-Request-Id": ""})
        assert generated.status_code == 200
        parsed_trace = uuid.UUID(generated.headers["x-trace-id"])
        parsed_request = uuid.UUID(generated.headers["x-request-id"])
        assert parsed_trace.version == 7
        assert parsed_request.version == 7


def test_security_headers_present(tmp_path: Path) -> None:
    with _client(tmp_path) as client:
        response = client.get("/health")
        assert response.headers["x-content-type-options"] == "nosniff"
        assert response.headers["x-frame-options"] == "SAMEORIGIN"
        assert response.headers["referrer-policy"] == "strict-origin-when-cross-origin"
        assert "camera=()" in response.headers["permissions-policy"]
