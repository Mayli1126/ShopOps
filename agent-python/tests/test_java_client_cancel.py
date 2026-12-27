from __future__ import annotations

import json
import uuid

import httpx
import pytest

from app.tools.java_client import ApprovalCancelResult, JavaClientError, JavaInternalClient

APPROVAL_ID = "44444444-4444-7444-8444-444444444444"
RUN_ID = "33333333-3333-7333-8333-333333333333"


def _client(handler) -> tuple[JavaInternalClient, httpx.AsyncClient]:
    http_client = httpx.AsyncClient(
        base_url="http://java.test",
        transport=httpx.MockTransport(handler),
    )
    client = JavaInternalClient(
        base_url="http://java.test",
        service_token="service-secret",
        client=http_client,
    )
    return client, http_client


@pytest.mark.asyncio
async def test_cancel_approval_success_headers_body_and_result_parsing() -> None:
    seen: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        return httpx.Response(
            200,
            json={
                "code": "OK",
                "message": "success",
                "data": {
                    "approval_id": APPROVAL_ID,
                    "status": "CANCELLED",
                    "executed": False,
                    "execution_result": None,
                },
                "trace_id": "trace-1",
                "request_id": "req-1",
            },
        )

    client, http_client = _client(handler)
    try:
        result = await client.cancel_approval(
            approval_id=APPROVAL_ID,
            run_id=RUN_ID,
            delegated_token="delegated-jwt-token",
            trace_id="trace-1",
            idempotency_key=f"cancel:{RUN_ID}:{APPROVAL_ID}",
            reason="run cancelled by user",
        )
        assert result == ApprovalCancelResult(
            approval_id=APPROVAL_ID,
            status="CANCELLED",
            executed=False,
            execution_result=None,
        )
        assert len(seen) == 1
        request = seen[0]
        assert request.method == "POST"
        assert request.url.path == f"/api/internal/approvals/{APPROVAL_ID}/cancel"
        assert request.headers["Authorization"] == "Bearer delegated-jwt-token"
        assert request.headers["X-Service-Token"] == "service-secret"
        assert request.headers["X-Agent-Run-Id"] == RUN_ID
        assert request.headers["X-Trace-Id"] == "trace-1"
        assert request.headers["Idempotency-Key"] == f"cancel:{RUN_ID}:{APPROVAL_ID}"
        assert json.loads(request.content) == {"reason": "run cancelled by user"}
    finally:
        await http_client.aclose()


@pytest.mark.asyncio
async def test_cancel_approval_executed_result_parsing() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={
                "code": "OK",
                "message": "success",
                "data": {
                    "approval_id": APPROVAL_ID,
                    "status": "EXECUTED",
                    "executed": True,
                    "execution_result": {"biz_id": "x"},
                },
            },
        )

    client, http_client = _client(handler)
    try:
        result = await client.cancel_approval(
            approval_id=APPROVAL_ID,
            run_id=RUN_ID,
            delegated_token="delegated-jwt-token",
            trace_id="trace-1",
            idempotency_key=f"cancel:{RUN_ID}:{APPROVAL_ID}",
            reason="r" * 600,
        )
        assert result.status == "EXECUTED"
        assert result.executed is True
        assert result.execution_result == {"biz_id": "x"}
    finally:
        await http_client.aclose()


@pytest.mark.asyncio
@pytest.mark.parametrize(
    ("status_code", "body_code", "expected_code"),
    [
        (400, "VALIDATION_ERROR", "VALIDATION_ERROR"),
        (401, "UNAUTHORIZED", "UNAUTHORIZED"),
        (403, "CROSS_STORE_ACCESS", "CROSS_STORE_ACCESS"),
        (404, "NOT_FOUND", "NOT_FOUND"),
        (409, "APPROVAL_CONSUMED", "APPROVAL_CONSUMED"),
        (409, "STATE_CONFLICT", "STATE_CONFLICT"),
        (429, "RATE_LIMITED", "RATE_LIMITED"),
        (500, "INTERNAL_ERROR", "INTERNAL_ERROR"),
    ],
)
async def test_cancel_approval_error_status_mapping(
    status_code: int, body_code: str, expected_code: str
) -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            status_code,
            json={
                "code": body_code,
                "message": "error secret-token-not-in-message",
                "details": {},
            },
        )

    client, http_client = _client(handler)
    try:
        with pytest.raises(JavaClientError) as exc:
            await client.cancel_approval(
                approval_id=APPROVAL_ID,
                run_id=RUN_ID,
                delegated_token="delegated-jwt-token",
                trace_id="trace-1",
                idempotency_key=f"cancel:{RUN_ID}:{APPROVAL_ID}",
            )
        assert exc.value.code.value == expected_code
        assert exc.value.http_status == status_code
        assert "delegated-jwt-token" not in str(exc.value)
    finally:
        await http_client.aclose()


@pytest.mark.asyncio
async def test_cancel_approval_network_timeout_and_invalid_response_are_controlled() -> None:
    def timeout_handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("timeout", request=request)

    client, http_client = _client(timeout_handler)
    try:
        with pytest.raises(JavaClientError) as exc:
            await client.cancel_approval(
                approval_id=APPROVAL_ID,
                run_id=RUN_ID,
                delegated_token="delegated-jwt-token",
                trace_id="trace-1",
                idempotency_key=f"cancel:{RUN_ID}:{APPROVAL_ID}",
            )
        assert exc.value.code.value == "INTERNAL_ERROR"
        assert exc.value.retryable is True
    finally:
        await http_client.aclose()

    def invalid_handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"code": "OK", "message": "success", "data": {"status": "CANCELLED"}})

    client2, http_client2 = _client(invalid_handler)
    try:
        with pytest.raises(JavaClientError) as exc2:
            await client2.cancel_approval(
                approval_id=APPROVAL_ID,
                run_id=RUN_ID,
                delegated_token="delegated-jwt-token",
                trace_id="trace-1",
                idempotency_key=f"cancel:{RUN_ID}:{APPROVAL_ID}",
            )
        assert exc2.value.code.value == "INTERNAL_ERROR"
    finally:
        await http_client2.aclose()
