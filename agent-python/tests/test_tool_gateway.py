from __future__ import annotations

import json
from datetime import timedelta

import httpx
import pytest

from app.runtime.time_utils import utc_now
from app.tools.contracts import ToolInvokeResult
from app.tools.gateway import ToolGateway
from app.tools.java_client import JavaClientError, JavaInternalClient
from app.tools.native import NativeToolExecutor
from app.tools.registry import load_tool_registry
from tests.runtime_helpers import FakeJavaClient, InMemoryToolCallStore

PRODUCT_ID = "11111111-1111-7111-8111-111111111111"
ORDER_ID = "22222222-2222-7222-8222-222222222222"
RUN_ID = "33333333-3333-7333-8333-333333333333"


def _gateway(fake_java=None, store=None):
    registry = load_tool_registry()
    java = fake_java or FakeJavaClient()
    gateway = ToolGateway(
        registry=registry,
        java_client=java,
        native_executor=NativeToolExecutor(),
        call_store=store,
    )
    return gateway, java


@pytest.mark.asyncio
async def test_gateway_rejects_invalid_schema_and_identity_fields_without_java_call() -> None:
    store = InMemoryToolCallStore()
    gateway, java = _gateway(store=store)
    invalid_schema = await gateway.invoke(
        run_id=RUN_ID,
        step_no=0,
        call_id="call-bad-schema",
        tool_name="get_product",
        args={},
        delegated_token="delegated-token",
        caller_roles=["OPS"],
        trace_id="trace-1",
    )
    assert invalid_schema.status == "FAILED"
    assert invalid_schema.error_code == "VALIDATION_ERROR"
    assert java.tool_calls == []

    identity = await gateway.invoke(
        run_id=RUN_ID,
        step_no=0,
        call_id="call-identity",
        tool_name="get_product",
        args={"product_id": PRODUCT_ID, "user_id": "attacker"},
        delegated_token="delegated-token",
        caller_roles=["OPS"],
        trace_id="trace-1",
    )
    assert identity.status == "FAILED"
    assert identity.error_code == "VALIDATION_ERROR"
    assert java.tool_calls == []

    nested_identity = await gateway.invoke(
        run_id=RUN_ID,
        step_no=0,
        call_id="call-nested-identity",
        tool_name="propose_purchase_order",
        args={
            "sku_id": PRODUCT_ID,
            "quantity": 1,
            "supplier": "供应商",
            "meta": {"store_id": "other-store"},
        },
        delegated_token="delegated-token",
        caller_roles=["OPS"],
        trace_id="trace-1",
    )
    assert nested_identity.status == "FAILED"
    assert nested_identity.error_code == "VALIDATION_ERROR"
    assert java.tool_calls == []
    statuses = {row.call_id: row.status for row in store.rows}
    assert statuses["call-bad-schema"] == "FAILED"
    assert statuses["call-identity"] == "FAILED"
    assert statuses["call-nested-identity"] == "FAILED"


@pytest.mark.asyncio
async def test_gateway_propose_purchase_order_requires_supplier_and_expected_at() -> None:
    store = InMemoryToolCallStore()
    gateway, java = _gateway(store=store)
    base_args = {
        "sku_id": PRODUCT_ID,
        "quantity": 2,
        "supplier": "供应商A",
        "expected_at": "2026-12-31T00:00:00Z",
    }
    missing_supplier = {key: value for key, value in base_args.items() if key != "supplier"}
    missing_expected = {key: value for key, value in base_args.items() if key != "expected_at"}

    for call_id, args in (
        ("call-missing-supplier", missing_supplier),
        ("call-missing-expected-at", missing_expected),
    ):
        result = await gateway.invoke(
            run_id=RUN_ID,
            step_no=0,
            call_id=call_id,
            tool_name="propose_purchase_order",
            args=args,
            delegated_token="delegated-token",
            caller_roles=["OPS"],
            trace_id="trace-1",
        )
        assert result.status == "FAILED"
        assert result.error_code == "VALIDATION_ERROR"
    assert java.tool_calls == []
    assert {row.call_id for row in store.rows} == {
        "call-missing-supplier",
        "call-missing-expected-at",
    }
    assert all(row.status == "FAILED" and row.error_code == "VALIDATION_ERROR" for row in store.rows)


@pytest.mark.asyncio
async def test_gateway_role_precheck_rejects_unauthorized_role() -> None:
    gateway, java = _gateway()
    result = await gateway.invoke(
        run_id=RUN_ID,
        step_no=0,
        call_id="call-role",
        tool_name="propose_purchase_order",
        args={
            "sku_id": PRODUCT_ID,
            "quantity": 5,
            "supplier": "供应商A",
            "expected_at": "2026-12-31T00:00:00Z",
        },
        delegated_token="delegated-token",
        caller_roles=["CS"],
        trace_id="trace-1",
    )
    assert result.status == "REJECTED"
    assert result.error_code == "FORBIDDEN"
    assert java.tool_calls == []


@pytest.mark.asyncio
async def test_gateway_idempotent_replay_and_conflict() -> None:
    store = InMemoryToolCallStore()
    gateway, java = _gateway(store=store)
    args = {"product_id": PRODUCT_ID}
    first = await gateway.invoke(
        run_id=RUN_ID,
        step_no=0,
        call_id="call-1",
        tool_name="get_product",
        args=args,
        delegated_token="delegated-token",
        caller_roles=["OPS"],
        trace_id="trace-1",
    )
    second = await gateway.invoke(
        run_id=RUN_ID,
        step_no=0,
        call_id="call-1",
        tool_name="get_product",
        args=args,
        delegated_token="delegated-token",
        caller_roles=["OPS"],
        trace_id="trace-1",
    )
    assert first.status == "OK"
    assert second.status == "OK"
    assert second.replayed is True
    assert second.data == first.data
    assert len(java.tool_calls) == 1
    assert java.tool_calls[0]["idempotency_key"] == f"{RUN_ID}:call-1"
    assert len(store.rows) == 1

    conflict = await gateway.invoke(
        run_id=RUN_ID,
        step_no=0,
        call_id="call-1",
        tool_name="get_product",
        args={"product_id": ORDER_ID},
        delegated_token="delegated-token",
        caller_roles=["OPS"],
        trace_id="trace-1",
    )
    assert conflict.status == "FAILED"
    assert conflict.error_code == "IDEMPOTENCY_CONFLICT"
    assert len(java.tool_calls) == 1


@pytest.mark.asyncio
async def test_gateway_hitl_waiting_human_does_not_execute_locally_and_redacts_trace() -> None:
    store = InMemoryToolCallStore()
    approval_id = "44444444-4444-7444-8444-444444444444"
    java = FakeJavaClient(
        tool_results={
            "propose_purchase_order": ToolInvokeResult(
                status="WAITING_HUMAN",
                data={"should_not_be_model_data": True},
                approval_id=approval_id,
                message="approval proposal created",
            )
        }
    )
    gateway, _ = _gateway(java, store)
    result = await gateway.invoke(
        run_id=RUN_ID,
        step_no=2,
        call_id="call-hitl",
        tool_name="propose_purchase_order",
        args={
            "sku_id": PRODUCT_ID,
            "quantity": 5,
            "supplier": "供应商A",
            "expected_at": "2026-12-31T00:00:00Z",
        },
        delegated_token="delegated-token",
        caller_roles=["OPS"],
        trace_id="trace-1",
    )
    assert result.status == "WAITING_HUMAN"
    assert result.approval_id == approval_id
    assert result.error_code is None
    assert len(java.tool_calls) == 1
    call = java.tool_calls[0]
    assert call["tool_name"] == "propose_purchase_order"
    assert call["call_id"] == "call-hitl"
    assert call["idempotency_key"] == f"{RUN_ID}:call-hitl"
    assert call["step_id"] == "step-2"
    assert store.rows[0].status == "WAITING_HUMAN"
    assert store.rows[0].approval_id == approval_id

    # Sensitive args/result are redacted before persistence.
    redacted_store = InMemoryToolCallStore()
    java2 = FakeJavaClient(
        tool_responder=lambda **kwargs: ToolInvokeResult(
            status="OK",
            data={"email": "buyer@example.com", "phone": "13800138000"},
        )
    )
    gateway2, _ = _gateway(java2, redacted_store)
    await gateway2.invoke(
        run_id=RUN_ID,
        step_no=0,
        call_id="call-redact",
        tool_name="contact_customer",
        args={
            "order_id": ORDER_ID,
            "content": "请联系 buyer@example.com 或 13800138000",
        },
        delegated_token="delegated-token",
        caller_roles=["OPS"],
        trace_id="trace-1",
    )
    stored_args = json.dumps(redacted_store.rows[0].args_json_redacted, ensure_ascii=False)
    stored_result = json.dumps(redacted_store.rows[0].result_json_redacted, ensure_ascii=False)
    assert "buyer@example.com" not in stored_args
    assert "13800138000" not in stored_args
    assert "buyer@example.com" not in stored_result
    assert "13800138000" not in stored_result


@pytest.mark.asyncio
async def test_gateway_native_never_calls_java_and_maps_errors() -> None:
    gateway, java = _gateway()
    native = await gateway.invoke(
        run_id=RUN_ID,
        step_no=0,
        call_id="call-native",
        tool_name="generate_listing",
        args={"product_id": PRODUCT_ID},
        delegated_token=None,
        caller_roles=["OPS"],
        trace_id="trace-1",
    )
    assert native.status == "OK"
    assert native.data["persisted"] is False
    assert java.tool_calls == []

    expired = await gateway.invoke(
        run_id=RUN_ID,
        step_no=0,
        call_id="call-expired",
        tool_name="get_product",
        args={"product_id": PRODUCT_ID},
        delegated_token="token",
        caller_roles=["OPS"],
        trace_id="trace-1",
        credential_expires_at=utc_now() - timedelta(seconds=1),
    )
    assert expired.status == "FAILED"
    assert expired.error_code == "DELEGATION_EXPIRED"
    assert java.tool_calls == []

    timeout_java = FakeJavaClient(
        tool_responder=lambda **kwargs: (_ for _ in ()).throw(
            JavaClientError("TOOL_TIMEOUT", "timeout", stage="tools_invoke")
        )
    )
    timeout_gateway, _ = _gateway(timeout_java)
    timed_out = await timeout_gateway.invoke(
        run_id=RUN_ID,
        step_no=0,
        call_id="call-timeout",
        tool_name="get_product",
        args={"product_id": PRODUCT_ID},
        delegated_token="token",
        caller_roles=["OPS"],
        trace_id="trace-1",
    )
    assert timed_out.status == "FAILED"
    assert timed_out.error_code == "TOOL_TIMEOUT"

    denied_java = FakeJavaClient(
        tool_responder=lambda **kwargs: (_ for _ in ()).throw(
            JavaClientError("CROSS_STORE_ACCESS", "denied", stage="tools_invoke")
        )
    )
    denied_gateway, _ = _gateway(denied_java)
    denied = await denied_gateway.invoke(
        run_id=RUN_ID,
        step_no=0,
        call_id="call-denied",
        tool_name="get_product",
        args={"product_id": PRODUCT_ID},
        delegated_token="token",
        caller_roles=["OPS"],
        trace_id="trace-1",
    )
    assert denied.status == "REJECTED"
    assert denied.error_code == "CROSS_STORE_ACCESS"


@pytest.mark.asyncio
async def test_java_client_headers_bodies_and_error_mapping_with_mock_http() -> None:
    seen: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        path = request.url.path
        if path == "/api/internal/authz/check":
            return httpx.Response(
                200,
                json={
                    "code": "OK",
                    "message": "success",
                    "data": {"allowed": True, "roles": ["STORE_ADMIN"], "user_id": "u1", "store_id": "s1"},
                },
            )
        if path == "/api/internal/auth/delegation":
            return httpx.Response(
                200,
                json={
                    "code": "OK",
                    "message": "success",
                    "data": {
                        "delegation_token": "delegated-jwt-token",
                        "token_type": "Bearer",
                        "expires_at": "2026-12-31T00:00:00Z",
                        "scope": "tool:invoke",
                    },
                },
            )
        if path == "/api/internal/tools/invoke":
            tool = json.loads(request.content.decode())["tool_name"]
            if tool == "timeout_tool":
                raise httpx.ReadTimeout("simulated timeout", request=request)
            if tool == "expired_tool":
                return httpx.Response(
                    401,
                    json={"code": "DELEGATION_EXPIRED", "message": "expired", "details": {}},
                )
            if tool == "forbidden_tool":
                return httpx.Response(
                    403,
                    json={"code": "CROSS_STORE_ACCESS", "message": "cross store", "details": {}},
                )
            if tool == "error_tool":
                return httpx.Response(
                    502,
                    json={"code": "TOOL_FAILED", "message": "backend tool error", "details": {}},
                )
            return httpx.Response(
                200,
                json={
                    "code": "OK",
                    "message": "success",
                    "data": {"status": "OK", "data": {"product_id": "p1"}, "error_code": None, "approval_id": None, "message": "ok"},
                },
            )
        return httpx.Response(404, json={"code": "NOT_FOUND", "message": "no", "details": {}})

    client = httpx.AsyncClient(
        base_url="http://java.test",
        transport=httpx.MockTransport(handler),
    )
    java = JavaInternalClient(
        base_url="http://java.test",
        service_token="service-secret",
        client=client,
    )
    try:
        authz = await java.check_authz(user_id="u1", store_id="s1", trace_id="trace-1")
        assert authz.allowed is True
        assert authz.roles == ["STORE_ADMIN"]

        credential = await java.issue_delegation(
            user_jwt="user-jwt-token",
            store_id="s1",
            run_id="r1",
            trace_id="trace-1",
        )
        assert credential.delegation_token == "delegated-jwt-token"
        assert credential.expires_at.year == 2026
        assert credential.expires_at.tzinfo is None

        result = await java.invoke_tool(
            tool_name="get_product",
            args={"product_id": "p1"},
            run_id="r1",
            step_id="step-0",
            call_id="call-1",
            idempotency_key="r1:call-1",
            delegated_token="delegated-jwt-token",
            trace_id="trace-1",
        )
        assert result.status == "OK"
        assert result.data == {"product_id": "p1"}

        authz_req, delegation_req, invoke_req = seen[0], seen[1], seen[2]
        assert authz_req.headers["X-Service-Token"] == "service-secret"
        assert "authorization" not in {k.lower() for k in authz_req.headers}
        assert json.loads(delegation_req.content) == {"store_id": "s1", "run_id": "r1"}
        assert delegation_req.headers["Authorization"] == "Bearer user-jwt-token"
        assert delegation_req.headers["X-Service-Token"] == "service-secret"
        assert delegation_req.headers["X-Trace-Id"] == "trace-1"
        assert invoke_req.headers["Authorization"] == "Bearer delegated-jwt-token"
        assert invoke_req.headers["X-Service-Token"] == "service-secret"
        assert invoke_req.headers["X-Agent-Run-Id"] == "r1"
        assert invoke_req.headers["X-Trace-Id"] == "trace-1"
        assert json.loads(invoke_req.content) == {
            "tool_name": "get_product",
            "args": {"product_id": "p1"},
            "run_id": "r1",
            "step_id": "step-0",
            "call_id": "call-1",
            "idempotency_key": "r1:call-1",
        }

        with pytest.raises(JavaClientError) as timeout_exc:
            await java.invoke_tool(
                tool_name="timeout_tool", args={}, run_id="r1", step_id="step-0",
                call_id="c2", idempotency_key="r1:c2", delegated_token="t", trace_id="t1",
            )
        assert timeout_exc.value.code.value == "TOOL_TIMEOUT"

        with pytest.raises(JavaClientError) as expired_exc:
            await java.invoke_tool(
                tool_name="expired_tool", args={}, run_id="r1", step_id="step-0",
                call_id="c3", idempotency_key="r1:c3", delegated_token="t", trace_id="t1",
            )
        assert expired_exc.value.code.value == "DELEGATION_EXPIRED"

        with pytest.raises(JavaClientError) as forbidden_exc:
            await java.invoke_tool(
                tool_name="forbidden_tool", args={}, run_id="r1", step_id="step-0",
                call_id="c4", idempotency_key="r1:c4", delegated_token="t", trace_id="t1",
            )
        assert forbidden_exc.value.code.value == "CROSS_STORE_ACCESS"

        with pytest.raises(JavaClientError) as error_exc:
            await java.invoke_tool(
                tool_name="error_tool", args={}, run_id="r1", step_id="step-0",
                call_id="c5", idempotency_key="r1:c5", delegated_token="t", trace_id="t1",
            )
        assert error_exc.value.code.value == "TOOL_FAILED"
    finally:
        await client.aclose()
