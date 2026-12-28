from __future__ import annotations

import uuid
from typing import Any

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import select

from app.factory import create_app
from app.models.entities import (
    AgentCheckpoint,
    AgentRun,
    AgentRunCredential,
    AgentRunWait,
    AgentToolCall,
)
from app.runtime.credentials import token_cipher_from_settings
from app.runtime.credentials import token_cipher_from_settings
from app.runtime.events import RuntimeEventConsumer
from app.runtime.run_service import RunService
from app.runtime.worker import RuntimeWorker
from app.tools.contracts import ToolInvokeResult
from app.tools.registry import load_tool_registry
from tests.conftest import make_token
from tests.runtime_helpers import FakeJavaClient

STORE_ID = "aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa"
ADMIN_USER = "22222222-2222-7222-8222-222222222222"
PRODUCT_ID = "44444444-4444-7444-8444-444444444444"
APPROVAL_ID = "55555555-5555-7555-8555-555555555555"


def _headers(rsa_keypair, user_id: str, extra: dict[str, str] | None = None) -> dict[str, str]:
    headers = {
        "Authorization": f"Bearer {make_token(rsa_keypair, sub=user_id, platform_role='NONE')}",
        "X-Store-Id": STORE_ID,
    }
    if extra:
        headers.update(extra)
    return headers


def _client(runtime_settings, rsa_keypair):
    fake_java = FakeJavaClient(
        strict_roles=True,
        roles_by_user_store={(ADMIN_USER, STORE_ID): ["STORE_ADMIN"]},
    )
    app = create_app(runtime_settings, configure_logging=False, start_background_tasks=False)
    app.state.java_client = fake_java
    return app, TestClient(app), fake_java


def _rpc(client, headers, method: str, params: dict[str, Any] | None = None, request_id: str = "1"):
    return client.post(
        "/api/agent/mcp",
        json={"jsonrpc": "2.0", "id": request_id, "method": method, "params": params or {}},
        headers=headers,
    )


def test_mcp_tools_call_persists_run_credential_tool_call_and_replays_retry(
    runtime_settings, rsa_keypair, db_session_factory
) -> None:
    app, client, fake_java = _client(runtime_settings, rsa_keypair)
    fake_java.tool_results["get_product"] = ToolInvokeResult(
        status="OK", data={"id": PRODUCT_ID, "title": "保温杯"}
    )
    headers = _headers(rsa_keypair, ADMIN_USER)
    params = {"name": "get_product", "arguments": {"product_id": PRODUCT_ID}}
    try:
        with client:
            first = _rpc(client, headers, "tools/call", params, request_id="persist-1")
            assert first.status_code == 200
            body = first.json()["result"]["structuredContent"]
            assert body["status"] == "OK"
            run_id = body["run_id"]
            call_id = body["call_id"]
            assert body["replayed"] is False
            assert len(fake_java.tool_calls) == 1
            assert len(fake_java.delegation_calls) == 1

            with db_session_factory() as session:
                run = session.get(AgentRun, run_id)
                assert run is not None
                assert run.status == "SUCCEEDED"
                assert run.user_id == ADMIN_USER
                assert run.store_id == STORE_ID
                assert run.agent_name == "mcp"
                assert run.execution_mode == "SINGLE"
                assert run.goal == "mcp.tools/call:get_product"
                checkpoint = session.execute(
                    select(AgentCheckpoint)
                    .where(AgentCheckpoint.run_id == run_id)
                    .order_by(AgentCheckpoint.version.desc())
                    .limit(1)
                ).scalar_one()
                state = checkpoint.state_json
                assert state["workflow"] == "mcp"
                assert state["routing_reason"] == "mcp:tools/call"
                assert state["execution_mode"] == "SINGLE"
                assert state["result_summary"]["outcome"] == "MCP_TOOL_OK"

                credential = session.execute(
                    select(AgentRunCredential).where(AgentRunCredential.run_id == run_id)
                ).scalar_one()
                assert credential.token_ciphertext != b"delegated-secret-token-value"
                assert b"delegated-secret-token-value" not in credential.token_ciphertext
                cipher = token_cipher_from_settings(runtime_settings)
                assert cipher.decrypt(credential.token_ciphertext) == "delegated-secret-token-value"

                tool_calls = session.execute(
                    select(AgentToolCall).where(AgentToolCall.run_id == run_id)
                ).scalars().all()
                assert len(tool_calls) == 1
                row = tool_calls[0]
                assert row.call_id == call_id
                assert row.tool_name == "get_product"
                assert row.status == "OK"
                assert row.idempotency_key == f"{run_id}:{call_id}"
                assert row.args_json_redacted == {"product_id": PRODUCT_ID}
                assert row.result_json_redacted["data"]["title"] == "保温杯"
                assert row.approval_id is None

            # External retry with same request id/tool/args replays without side effects.
            second = _rpc(client, headers, "tools/call", params, request_id="persist-1")
            second_body = second.json()["result"]["structuredContent"]
            assert second_body["run_id"] == run_id
            assert second_body["call_id"] == call_id
            assert second_body["replayed"] is True
            assert second_body["status"] == "OK"
            assert len(fake_java.tool_calls) == 1
            assert len(fake_java.delegation_calls) == 1
            with db_session_factory() as session:
                assert len(session.execute(select(AgentRun)).scalars().all()) == 1
                assert len(session.execute(select(AgentToolCall)).scalars().all()) == 1

            # New request id derives a distinct run/call id.
            third = _rpc(client, headers, "tools/call", params, request_id="persist-2")
            third_body = third.json()["result"]["structuredContent"]
            assert third_body["run_id"] != run_id
            assert third_body["call_id"] != call_id
            assert third_body["replayed"] is False
            assert len(fake_java.tool_calls) == 2
    finally:
        client.close()


def test_mcp_hitl_persists_run_wait_and_approval_linkage_and_retry(
    runtime_settings, rsa_keypair, db_session_factory
) -> None:
    app, client, fake_java = _client(runtime_settings, rsa_keypair)
    fake_java.tool_results["send_customer_reply"] = ToolInvokeResult(
        status="WAITING_HUMAN", approval_id=APPROVAL_ID, message="confirmation required"
    )
    headers = _headers(rsa_keypair, ADMIN_USER)
    params = {
        "name": "send_customer_reply",
        "arguments": {"ticket_id": str(uuid.uuid4()), "message_id": str(uuid.uuid4())},
    }
    try:
        with client:
            response = _rpc(client, headers, "tools/call", params, request_id="hitl-persist-1")
            structured = response.json()["result"]["structuredContent"]
            assert structured["status"] == "WAITING_HUMAN"
            assert structured["approval_id"] == APPROVAL_ID
            run_id = structured["run_id"]
            call_id = structured["call_id"]
            assert structured["replayed"] is False
            assert len(fake_java.tool_calls) == 1
            assert len(fake_java.delegation_calls) == 1
            # Java delegation run_id is the real persisted Run id (approval linkage).
            assert fake_java.delegation_calls[0]["run_id"] == run_id

            with db_session_factory() as session:
                run = session.get(AgentRun, run_id)
                assert run is not None and run.status == "WAITING_CONFIRMATION"
                waits = session.execute(
                    select(AgentRunWait).where(AgentRunWait.run_id == run_id)
                ).scalars().all()
                assert len(waits) == 1
                assert waits[0].wait_type == "CONFIRMATION"
                assert waits[0].correlation_key == APPROVAL_ID
                assert waits[0].status == "WAITING"
                assert waits[0].run_id == run_id
                tool_call = session.execute(
                    select(AgentToolCall).where(AgentToolCall.run_id == run_id)
                ).scalar_one()
                assert tool_call.status == "WAITING_HUMAN"
                assert tool_call.approval_id == APPROVAL_ID
                assert tool_call.call_id == call_id
                assert session.execute(
                    select(AgentRunCredential).where(AgentRunCredential.run_id == run_id)
                ).scalar_one() is not None
                checkpoint = session.execute(
                    select(AgentCheckpoint)
                    .where(AgentCheckpoint.run_id == run_id)
                    .order_by(AgentCheckpoint.version.desc())
                    .limit(1)
                ).scalar_one()
                assert checkpoint.state_json["pending_approval"]["approval_id"] == APPROVAL_ID
                assert checkpoint.approval_id == APPROVAL_ID

            retry = _rpc(client, headers, "tools/call", params, request_id="hitl-persist-1")
            retry_body = retry.json()["result"]["structuredContent"]
            assert retry_body["status"] == "WAITING_HUMAN"
            assert retry_body["approval_id"] == APPROVAL_ID
            assert retry_body["run_id"] == run_id
            assert retry_body["replayed"] is True
            assert len(fake_java.tool_calls) == 1
            assert len(fake_java.delegation_calls) == 1
            with db_session_factory() as session:
                assert len(session.execute(select(AgentRun)).scalars().all()) == 1
                assert len(session.execute(select(AgentRunWait)).scalars().all()) == 1
                assert len(session.execute(select(AgentToolCall)).scalars().all()) == 1
    finally:
        client.close()


@pytest.mark.asyncio
async def test_mcp_hitl_resume_event_closes_run_without_duplicate_tool_call(
    runtime_settings, rsa_keypair, db_session_factory
) -> None:
    app, client, fake_java = _client(runtime_settings, rsa_keypair)
    fake_java.tool_results["send_customer_reply"] = ToolInvokeResult(
        status="WAITING_HUMAN", approval_id=APPROVAL_ID, message="confirmation required"
    )
    headers = _headers(rsa_keypair, ADMIN_USER)
    params = {
        "name": "send_customer_reply",
        "arguments": {"ticket_id": str(uuid.uuid4()), "message_id": str(uuid.uuid4())},
    }
    worker = RuntimeWorker(
        settings=runtime_settings,
        session_factory=db_session_factory,
        registry=load_tool_registry(),
        java_client=fake_java,
        model_gateway=app.state.model_gateway,
        knowledge_service=app.state.knowledge_service,
        skill_resolver=app.state.skill_resolver,
        intent_recognizer=app.state.intent_recognizer,
    )
    try:
        with client:
            response = _rpc(client, headers, "tools/call", params, request_id="hitl-resume-1")
            run_id = response.json()["result"]["structuredContent"]["run_id"]
            envelope = {
                "event_id": str(uuid.uuid4()),
                "event_type": "approval.executed",
                "occurred_at": "2026-12-28T10:00:00Z",
                "trace_id": str(uuid.uuid4()),
                "store_id": STORE_ID,
                "aggregate_type": "APPROVAL",
                "aggregate_id": APPROVAL_ID,
                "aggregate_version": 1,
                "payload": {"approval_id": APPROVAL_ID, "action_type": "SEND_CUSTOMER_REPLY", "status": "EXECUTED"},
            }
            consumer = RuntimeEventConsumer(session_factory=db_session_factory)
            assert consumer.handle_envelope(envelope) is True
            assert await worker.run_once() == run_id
            with db_session_factory() as session:
                run = session.get(AgentRun, run_id)
                assert run.status == "SUCCEEDED"
                waits = session.execute(select(AgentRunWait).where(AgentRunWait.run_id == run_id)).scalars().all()
                assert waits[0].status == "RESOLVED"
                checkpoint = session.execute(
                    select(AgentCheckpoint)
                    .where(AgentCheckpoint.run_id == run_id)
                    .order_by(AgentCheckpoint.version.desc())
                    .limit(1)
                ).scalar_one()
                assert checkpoint.state_json["result_summary"]["outcome"] == "MCP_APPROVAL_EXECUTED"
            assert len(fake_java.tool_calls) == 1  # resume did not re-invoke Java tool

            # Retry same MCP request now observes resolved Run summary, still no duplicate side effect.
            retry = _rpc(client, headers, "tools/call", params, request_id="hitl-resume-1")
            retry_body = retry.json()["result"]["structuredContent"]
            assert retry_body["replayed"] is True
            assert retry_body["run_id"] == run_id
            assert retry_body["status"] == "OK"
            assert retry_body["data"]["run_status"] == "SUCCEEDED"
            assert retry_body["data"]["outcome"] == "MCP_APPROVAL_EXECUTED"
            assert retry_body["approval_id"] == APPROVAL_ID
            assert len(fake_java.tool_calls) == 1
            assert len(fake_java.delegation_calls) == 1
    finally:
        client.close()


@pytest.mark.asyncio
async def test_mcp_hitl_run_can_be_cancelled_via_existing_run_service_and_retry_replays_cancelled(
    runtime_settings, rsa_keypair, db_session_factory
) -> None:
    app, client, fake_java = _client(runtime_settings, rsa_keypair)
    fake_java.tool_results["send_customer_reply"] = ToolInvokeResult(
        status="WAITING_HUMAN", approval_id=APPROVAL_ID, message="confirmation required"
    )
    headers = _headers(rsa_keypair, ADMIN_USER)
    params = {
        "name": "send_customer_reply",
        "arguments": {"ticket_id": str(uuid.uuid4()), "message_id": str(uuid.uuid4())},
    }
    try:
        with client:
            response = _rpc(client, headers, "tools/call", params, request_id="hitl-cancel-1")
            run_id = response.json()["result"]["structuredContent"]["run_id"]
            with db_session_factory() as session:
                service = RunService(
                    settings=runtime_settings,
                    registry=load_tool_registry(),
                    java_client=fake_java,
                    token_cipher=token_cipher_from_settings(runtime_settings),
                )
                run, actions, message = await service.cancel_run(
                    session, run_id, trace_id=str(uuid.uuid4())
                )
                assert run.status == "CANCELLED"
            with db_session_factory() as session:
                wait = session.execute(select(AgentRunWait).where(AgentRunWait.run_id == run_id)).scalar_one()
                assert wait.status == "CANCELLED"
            assert fake_java.approval_cancel_calls
            assert fake_java.approval_cancel_calls[-1]["approval_id"] == APPROVAL_ID
            assert fake_java.approval_cancel_calls[-1]["run_id"] == run_id

            retry = _rpc(client, headers, "tools/call", params, request_id="hitl-cancel-1")
            retry_body = retry.json()["result"]["structuredContent"]
            assert retry_body["replayed"] is True
            assert retry_body["run_id"] == run_id
            assert retry_body["status"] == "REJECTED"
            assert retry_body["data"]["run_status"] == "CANCELLED"
            assert len(fake_java.tool_calls) == 1
    finally:
        client.close()
