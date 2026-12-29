"""Optional live Python↔Java internal API contract smoke test (skipped in CI by default).

Required environment variables (never commit real values):
  LIVE_JAVA_BASE_URL, LIVE_USER_JWT, LIVE_STORE_ID, LIVE_SERVICE_TOKEN, LIVE_RUN_ID
Optional:
  LIVE_READ_TOOL (default list_products), LIVE_READ_ARGS_JSON (default {"page":1,"page_size":5})
"""
from __future__ import annotations

import json
import os
import uuid

import pytest

from app.tools.java_client import JavaInternalClient

pytestmark = pytest.mark.integration

REQUIRED_ENV = (
    "LIVE_JAVA_BASE_URL",
    "LIVE_USER_JWT",
    "LIVE_STORE_ID",
    "LIVE_SERVICE_TOKEN",
    "LIVE_RUN_ID",
)


@pytest.mark.asyncio
async def test_live_java_delegation_and_read_only_tool_contract() -> None:
    missing = [name for name in REQUIRED_ENV if not os.environ.get(name, "").strip()]
    if missing:
        pytest.skip("live Java contract test skipped; missing: " + ", ".join(missing))
    base_url = os.environ["LIVE_JAVA_BASE_URL"].strip()
    user_jwt = os.environ["LIVE_USER_JWT"].strip()
    store_id = os.environ["LIVE_STORE_ID"].strip()
    service_token = os.environ["LIVE_SERVICE_TOKEN"].strip()
    run_id = os.environ["LIVE_RUN_ID"].strip()
    tool_name = os.environ.get("LIVE_READ_TOOL", "get_inventory").strip() or "get_inventory"
    raw_args = os.environ.get("LIVE_READ_ARGS_JSON", '{"page": 1, "page_size": 5}')
    args = json.loads(raw_args)
    if not isinstance(args, dict):
        pytest.fail("LIVE_READ_ARGS_JSON must be a JSON object")
    if tool_name == "get_inventory" and "page" not in args:
        args["page"] = 1
        args["page_size"] = 5

    client = JavaInternalClient(
        base_url=base_url,
        service_token=service_token,
        timeout_seconds=15.0,
    )
    trace_id = str(uuid.uuid4())
    try:
        credential = await client.issue_delegation(
            user_jwt=user_jwt,
            store_id=store_id,
            run_id=run_id,
            trace_id=trace_id,
        )
        assert credential.delegation_token
        assert credential.token_type.lower() == "bearer"
        assert credential.expires_at is not None

        call_id = f"live-read-{uuid.uuid4()}"
        result = await client.invoke_tool(
            tool_name=tool_name,
            args=args,
            run_id=run_id,
            step_id="live-step-1",
            call_id=call_id,
            idempotency_key=f"{run_id}:{call_id}",
            delegated_token=credential.delegation_token,
            trace_id=trace_id,
        )
        assert result.status in {"OK", "WAITING_HUMAN", "REJECTED", "FAILED"}
        assert result.status == "OK", f"live read-only tool returned {result.status}: {result.error_code}"
        assert isinstance(result.data, dict)
    finally:
        await client.close()


@pytest.mark.asyncio
async def test_live_java_delegation_read_and_hitl_proposal() -> None:
    """Gated live smoke: delegation -> read tool -> HITL proposal -> best-effort cancel.

    Extra environment variables (never commit real values):
      LIVE_HITL_TOOL (e.g. propose_purchase_order / send_customer_reply)
      LIVE_HITL_ARGS_JSON (valid tool args JSON for that store fixture)
    """
    required = ("LIVE_HITL_TOOL", "LIVE_HITL_ARGS_JSON")
    missing = [name for name in (*REQUIRED_ENV, *required) if not os.environ.get(name, "").strip()]
    if missing:
        pytest.skip("live Java HITL test skipped; missing: " + ", ".join(missing))
    base_url = os.environ["LIVE_JAVA_BASE_URL"].strip()
    user_jwt = os.environ["LIVE_USER_JWT"].strip()
    store_id = os.environ["LIVE_STORE_ID"].strip()
    service_token = os.environ["LIVE_SERVICE_TOKEN"].strip()
    run_id = os.environ["LIVE_RUN_ID"].strip()
    read_tool = os.environ.get("LIVE_READ_TOOL", "get_inventory").strip() or "get_inventory"
    read_args = json.loads(os.environ.get("LIVE_READ_ARGS_JSON", '{"page": 1, "page_size": 5}'))
    if read_tool == "get_inventory" and "page" not in read_args:
        read_args["page"] = 1
        read_args["page_size"] = 5
    hitl_tool = os.environ["LIVE_HITL_TOOL"].strip()
    hitl_args = json.loads(os.environ["LIVE_HITL_ARGS_JSON"])
    if not isinstance(hitl_args, dict):
        pytest.fail("LIVE_HITL_ARGS_JSON must be a JSON object")

    client = JavaInternalClient(
        base_url=base_url,
        service_token=service_token,
        timeout_seconds=20.0,
    )
    trace_id = str(uuid.uuid4())
    try:
        credential = await client.issue_delegation(
            user_jwt=user_jwt,
            store_id=store_id,
            run_id=run_id,
            trace_id=trace_id,
        )
        read_call_id = f"live-read-{uuid.uuid4()}"
        read_result = await client.invoke_tool(
            tool_name=read_tool,
            args=read_args,
            run_id=run_id,
            step_id="live-step-1",
            call_id=read_call_id,
            idempotency_key=f"{run_id}:{read_call_id}",
            delegated_token=credential.delegation_token,
            trace_id=trace_id,
        )
        assert read_result.status == "OK", f"live read tool returned {read_result.status}: {read_result.error_code}"

        hitl_call_id = f"live-hitl-{uuid.uuid4()}"
        hitl_result = await client.invoke_tool(
            tool_name=hitl_tool,
            args=hitl_args,
            run_id=run_id,
            step_id="live-step-2",
            call_id=hitl_call_id,
            idempotency_key=f"{run_id}:{hitl_call_id}",
            delegated_token=credential.delegation_token,
            trace_id=trace_id,
        )
        assert hitl_result.status == "WAITING_HUMAN", (
            f"live HITL tool returned {hitl_result.status}: {hitl_result.error_code}"
        )
        assert hitl_result.approval_id
        approval_id = hitl_result.approval_id
        try:
            cancelled = await client.cancel_approval(
                approval_id=approval_id,
                run_id=run_id,
                delegated_token=credential.delegation_token,
                trace_id=trace_id,
                idempotency_key=f"live-cancel:{run_id}:{approval_id}",
            )
            assert cancelled.approval_id == approval_id
        except Exception as exc:  # cleanup must not hide the primary HITL assertion
            print("live smoke cleanup cancel warning:", type(exc).__name__)
    finally:
        await client.close()
