from __future__ import annotations

import json
import uuid

from fastapi.testclient import TestClient

from app.factory import create_app
from app.tools.contracts import ToolInvokeResult
from tests.conftest import make_token
from tests.runtime_helpers import FakeJavaClient

STORE_ID = "aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa"
CS_USER = "11111111-1111-7111-8111-111111111111"
ADMIN_USER = "22222222-2222-7222-8222-222222222222"
OUTSIDER = "33333333-3333-7333-8333-333333333333"
PRODUCT_ID = "44444444-4444-7444-8444-444444444444"
APPROVAL_ID = "55555555-5555-7555-8555-555555555555"


def _auth(rsa_keypair, user_id: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {make_token(rsa_keypair, sub=user_id, platform_role='NONE')}"}


def _app_client(runtime_settings, rsa_keypair):
    fake_java = FakeJavaClient(
        strict_roles=True,
        roles_by_user_store={
            (CS_USER, STORE_ID): ["CS"],
            (ADMIN_USER, STORE_ID): ["STORE_ADMIN"],
        },
    )
    app = create_app(runtime_settings, configure_logging=False, start_background_tasks=False)
    app.state.java_client = fake_java
    return app, TestClient(app), fake_java


def _rpc(client, headers, method, params=None, request_id="1", extra_headers=None):
    return client.post(
        "/api/agent/mcp",
        json={"jsonrpc": "2.0", "id": request_id, "method": method, "params": params or {}},
        headers={**headers, **({"X-Store-Id": STORE_ID} if "X-Store-Id" not in headers else {}), **(extra_headers or {})},
    )


def test_mcp_auth_initialize_and_role_filtered_tools_list(runtime_settings, rsa_keypair) -> None:
    app, client, fake_java = _app_client(runtime_settings, rsa_keypair)
    try:
        with client:
            # Auth and X-Store-Id required.
            missing_auth = client.post(
                "/api/agent/mcp",
                json={"jsonrpc": "2.0", "id": "1", "method": "tools/list"},
                headers={"X-Store-Id": STORE_ID},
            )
            assert missing_auth.status_code == 401
            missing_store = client.post(
                "/api/agent/mcp",
                json={"jsonrpc": "2.0", "id": "1", "method": "tools/list"},
                headers=_auth(rsa_keypair, CS_USER),
            )
            assert missing_store.status_code == 400

            init = _rpc(client, _auth(rsa_keypair, CS_USER), "initialize", {})
            assert init.status_code == 200
            init_body = init.json()
            assert init_body["result"]["protocolVersion"]
            assert init_body["result"]["capabilities"]["tools"] == {}

            notification = _rpc(client, _auth(rsa_keypair, CS_USER), "notifications/initialized", {})
            assert notification.status_code == 202

            # Default ops_general filtered by CS role: no purchase order proposal.
            listed = _rpc(client, _auth(rsa_keypair, CS_USER), "tools/list", {})
            assert listed.status_code == 200
            tools = listed.json()["result"]["tools"]
            names = {tool["name"] for tool in tools}
            assert "get_product" in names
            assert "get_support_ticket" in names
            assert "propose_purchase_order" not in names
            assert all({"name", "description", "inputSchema"} <= set(tool) for tool in tools)

            # customer_service skill narrows to its 14-tool manifest ∩ CS role permissions.
            sk = _rpc(
                client,
                _auth(rsa_keypair, CS_USER),
                "tools/list",
                {"skill": "customer_service"},
            )
            skill_names = {tool["name"] for tool in sk.json()["result"]["tools"]}
            assert "list_products" not in skill_names  # CS excluded by specs/tools
            assert "send_customer_reply" in skill_names
            assert "propose_refund" in skill_names
            assert "propose_purchase_order" not in skill_names
            assert "query_ad_performance" not in skill_names

            # mcp_scope tool allowlist further filters.
            scoped = _rpc(
                client,
                _auth(rsa_keypair, ADMIN_USER),
                "tools/list",
                {"skill": "customer_service", "mcp_scope": {"tools": ["get_support_ticket", "send_customer_reply"]}},
            )
            assert {tool["name"] for tool in scoped.json()["result"]["tools"]} == {
                "get_support_ticket",
                "send_customer_reply",
            }

            unknown_method = _rpc(client, _auth(rsa_keypair, CS_USER), "unknown/method", {})
            assert unknown_method.json()["error"]["code"] == -32601
            unknown_skill = _rpc(
                client, _auth(rsa_keypair, CS_USER), "tools/list", {"skill": "not_a_skill"}
            )
            assert unknown_skill.json()["error"]["code"] == -32602

            outsider = _rpc(client, _auth(rsa_keypair, OUTSIDER), "tools/list", {})
            assert outsider.status_code == 403
            assert outsider.json()["code"] == "CROSS_STORE_ACCESS"
    finally:
        client.close()


def test_mcp_tools_call_gateway_hitl_and_whitelist(runtime_settings, rsa_keypair) -> None:
    app, client, fake_java = _app_client(runtime_settings, rsa_keypair)
    fake_java.tool_results = {
        "get_product": ToolInvokeResult(status="OK", data={"id": PRODUCT_ID, "title": "保温杯"}),
        "send_customer_reply": ToolInvokeResult(
            status="WAITING_HUMAN",
            approval_id=APPROVAL_ID,
            message="confirmation required",
        ),
    }
    try:
        with client:
            admin_headers = _auth(rsa_keypair, ADMIN_USER)
            native = _rpc(
                client,
                admin_headers,
                "tools/call",
                {
                    "name": "generate_listing",
                    "arguments": {"product_id": PRODUCT_ID},
                    "skill": "product_ops",
                    "mcp_scope": {"tools": ["generate_listing"]},
                },
            )
            assert native.status_code == 200
            payload = native.json()["result"]
            assert payload["isError"] is False
            assert payload["structuredContent"]["status"] == "OK"
            assert payload["structuredContent"]["data"]["persisted"] is False
            assert fake_java.tool_calls == []

            java_call = _rpc(
                client,
                admin_headers,
                "tools/call",
                {"name": "get_product", "arguments": {"product_id": PRODUCT_ID}},
            )
            assert java_call.status_code == 200
            body = java_call.json()["result"]["structuredContent"]
            assert body["status"] == "OK"
            assert body["data"]["title"] == "保温杯"
            assert fake_java.tool_calls[-1]["tool_name"] == "get_product"
            assert fake_java.delegation_calls

            hitl = _rpc(
                client,
                admin_headers,
                "tools/call",
                {
                    "name": "send_customer_reply",
                    "arguments": {
                        "ticket_id": str(uuid.uuid4()),
                        "message_id": str(uuid.uuid4()),
                    },
                },
            )
            hitl_result = hitl.json()["result"]["structuredContent"]
            assert hitl_result["status"] == "WAITING_HUMAN"
            assert hitl_result["approval_id"] == APPROVAL_ID
            assert hitl.json()["result"]["isError"] is False

            # CS role cannot call propose_purchase_order; rejected before Java delegation/tool invoke.
            cs_headers = _auth(rsa_keypair, CS_USER)
            before_delegations = len(fake_java.delegation_calls)
            disallowed = _rpc(
                client,
                cs_headers,
                "tools/call",
                {
                    "name": "propose_purchase_order",
                    "arguments": {
                        "sku_id": PRODUCT_ID,
                        "quantity": 1,
                        "supplier": "x",
                        "expected_at": "2026-12-31T00:00:00Z",
                    },
                },
            )
            assert disallowed.json()["error"]["code"] == -32602
            assert len(fake_java.delegation_calls) == before_delegations

            # Identity/system fields rejected by Tool Gateway before Java invocation.
            before_tool_calls = len(fake_java.tool_calls)
            bad_args = _rpc(
                client,
                admin_headers,
                "tools/call",
                {
                    "name": "get_product",
                    "arguments": {"product_id": PRODUCT_ID, "user_id": "attacker"},
                },
            )
            bad_body = bad_args.json()["result"]["structuredContent"]
            assert bad_body["status"] == "FAILED"
            assert bad_body["error_code"] == "VALIDATION_ERROR"
            assert len(fake_java.tool_calls) == before_tool_calls

            # Streamable HTTP SSE response when Accept requests text/event-stream.
            sse = client.post(
                "/api/agent/mcp",
                json={"jsonrpc": "2.0", "id": "sse-1", "method": "tools/list", "params": {}},
                headers={**admin_headers, "X-Store-Id": STORE_ID, "Accept": "text/event-stream"},
            )
            assert sse.status_code == 200
            assert sse.headers["content-type"].startswith("text/event-stream")
            data_line = [line for line in sse.text.splitlines() if line.startswith("data: ")][0]
            parsed = json.loads(data_line[6:])
            assert parsed["jsonrpc"] == "2.0" and parsed["id"] == "sse-1"
    finally:
        client.close()
