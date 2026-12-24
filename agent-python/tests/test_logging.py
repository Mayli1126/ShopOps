from __future__ import annotations

import io
import json
import logging
import uuid
from pathlib import Path

from fastapi.testclient import TestClient

from app.factory import create_app
from app.observability.context import get_context, reset_context, set_context
from app.observability.logging import CANONICAL_FIELDS, get_logger, log_event, setup_logging
from tests.conftest import build_settings


def _parse_lines(output: str) -> list[dict]:
    return [json.loads(line) for line in output.splitlines() if line.strip().startswith("{")]


def test_json_log_contains_canonical_fields_and_redacts_sensitive_values() -> None:
    stream = io.StringIO()
    setup_logging("INFO", stream=stream)
    tokens = set_context(trace_id="trace-1", request_id="request-1", run_id="run-1")
    try:
        logger = get_logger("shopops.test")
        log_event(
            logger,
            "info",
            "test.event",
            "contact user@example.com or 13800138000",
            password="raw-password",
            service_token="raw-service-token",
            authorization="Bearer abc.def.ghi",
            token_input=12,
            duration_ms=7,
            status="OK",
        )
    finally:
        reset_context(tokens)

    payload = _parse_lines(stream.getvalue())[-1]
    for field in CANONICAL_FIELDS:
        assert field in payload
    assert payload["service"] == "python"
    assert payload["level"] == "info"
    assert payload["event"] == "test.event"
    assert payload["trace_id"] == "trace-1"
    assert payload["request_id"] == "request-1"
    assert payload["run_id"] == "run-1"
    assert payload["password"] == "[REDACTED]"
    assert payload["service_token"] == "[REDACTED]"
    assert payload["authorization"] == "[REDACTED]"
    assert payload["token_input"] == 12
    assert "raw-password" not in stream.getvalue()
    assert "raw-service-token" not in stream.getvalue()
    assert "user@example.com" not in payload["message"]
    assert "13800138000" not in payload["message"]
    assert payload["duration_ms"] == 7
    assert payload["status"] == "OK"
    assert payload["ts"].endswith("Z")


def test_logging_exception_does_not_emit_traceback() -> None:
    stream = io.StringIO()
    setup_logging("INFO", stream=stream)
    logger = get_logger("shopops.test.error")
    try:
        raise ValueError("db password=super-secret")
    except ValueError:
        logger.error("operation failed", exc_info=True, extra={"event": "test.error"})
    text = stream.getvalue()
    payload = _parse_lines(text)[-1]
    assert payload["error_type"] == "ValueError"
    assert "Traceback" not in text
    assert "super-secret" not in text


def test_request_middleware_logs_trace_and_duration(tmp_path: Path) -> None:
    stream = io.StringIO()
    setup_logging("INFO", stream=stream)
    app = create_app(build_settings(tmp_path), configure_logging=False)
    trace_id = str(uuid.uuid4())
    request_id = str(uuid.uuid4())
    with TestClient(app) as client:
        response = client.get(
            "/health",
            headers={
                "X-Trace-Id": trace_id,
                "X-Request-Id": request_id,
                "Authorization": "Bearer should-never-be-logged",
            },
        )
        assert response.status_code == 200

    events = [item for item in _parse_lines(stream.getvalue()) if item.get("event") == "http.request"]
    assert events
    access = events[-1]
    assert access["trace_id"] == trace_id
    assert access["request_id"] == request_id
    assert access["status"] == 200
    assert isinstance(access["duration_ms"], int)
    assert access["method"] == "GET"
    assert access["path"] == "/health"
    assert access["service"] == "python"
    assert "should-never-be-logged" not in stream.getvalue()
    assert get_context()["trace_id"] is None
