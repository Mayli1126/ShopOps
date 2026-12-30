from __future__ import annotations

import uuid
from datetime import timedelta

from fastapi.testclient import TestClient
from sqlalchemy import select

from app.core.ids import new_uuid7_str
from app.factory import create_app
from app.model_gateway.contracts import FakeTurn
from app.model_gateway.fake import FakeModelProvider
from app.model_gateway.gateway import ModelGateway
from app.models.entities import (
    AgentCheckpoint,
    AgentRun,
    AgentRunCredential,
    AgentRunEvent,
    AgentRunWait,
    AgentToolCall,
)
from app.runtime.credentials import TokenCipher
from app.runtime.state_machine import TERMINAL_STATES
from app.runtime.time_utils import utc_now
from app.runtime.worker import RuntimeWorker
from app.tools.java_client import JavaClientError
from app.tools.registry import load_tool_registry
from tests.conftest import make_token
from tests.runtime_helpers import FakeJavaClient


def _build_client(runtime_settings, java_client=None, script=None):
    app = create_app(runtime_settings, configure_logging=False, start_background_tasks=False)
    app.state.java_client = java_client or FakeJavaClient()
    if script is not None:
        app.state.model_provider = FakeModelProvider(script=script)
        app.state.model_gateway = ModelGateway(app.state.model_provider)
    return app, TestClient(app)


def _auth(rsa_keypair, user_id: str) -> dict[str, str]:
    token = make_token(rsa_keypair, sub=user_id)
    return {"Authorization": f"Bearer {token}"}


def _idem() -> str:
    return f"idem-{uuid.uuid4()}"


def test_create_run_auth_validation_credentials_and_idempotency(
    runtime_settings, runtime_db_url, rsa_keypair, db_engine, db_session_factory
) -> None:
    user_id = str(uuid.uuid4())
    store_id = str(uuid.uuid4())
    denied_user = str(uuid.uuid4())
    fake_java = FakeJavaClient()
    app, client = _build_client(runtime_settings, fake_java)
    try:
        with client:
            # Auth required.
            missing = client.post(
                "/api/agent/runs",
                json={"store_id": store_id, "goal": "盘点低库存商品"},
                headers={"Idempotency-Key": _idem()},
            )
            assert missing.status_code == 401
            assert missing.json()["code"] == "UNAUTHORIZED"

            # Idempotency-Key required.
            no_idem = client.post(
                "/api/agent/runs",
                json={"store_id": store_id, "goal": "盘点低库存商品"},
                headers=_auth(rsa_keypair, user_id),
            )
            assert no_idem.status_code == 400
            assert no_idem.json()["code"] == "VALIDATION_ERROR"

            # Extra fields rejected.
            extra = client.post(
                "/api/agent/runs",
                json={"store_id": store_id, "goal": "x", "user_id": "attacker"},
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            assert extra.status_code == 400

            # Non-member rejected before delegation / run creation.
            denied_java = FakeJavaClient(denied_users={denied_user})
            app.state.java_client = denied_java
            denied = client.post(
                "/api/agent/runs",
                json={"store_id": store_id, "goal": "盘点低库存商品"},
                headers={**_auth(rsa_keypair, denied_user), "Idempotency-Key": _idem()},
            )
            assert denied.status_code == 403
            assert denied.json()["code"] == "CROSS_STORE_ACCESS"
            assert denied_java.delegation_calls == []
            with db_session_factory() as session:
                assert session.execute(select(AgentRun)).scalars().all() == []

            # Delegation failure must not create a run.
            failing_java = FakeJavaClient(
                delegation_error=JavaClientError("FORBIDDEN", "cannot delegate", stage="delegation")
            )
            app.state.java_client = failing_java
            failed = client.post(
                "/api/agent/runs",
                json={"store_id": store_id, "goal": "盘点低库存商品"},
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            assert failed.status_code == 403
            assert failed.json()["code"] == "FORBIDDEN"
            with db_session_factory() as session:
                assert session.execute(select(AgentRun)).scalars().all() == []

            app.state.java_client = fake_java
            headers = {**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()}
            created = client.post(
                "/api/agent/runs",
                json={
                    "store_id": store_id,
                    "goal": "盘点低库存商品",
                    "conversation_id": str(uuid.uuid4()),
                },
                headers=headers,
            )
            assert created.status_code == 202
            body = created.json()
            assert body["code"] == "OK"
            data = body["data"]
            run_id = data["run_id"]
            assert data["status"] == "PENDING"
            assert uuid.UUID(run_id).version == 7
            assert uuid.UUID(data["trace_id"])
            assert len(fake_java.authz_calls) == 1
            assert len(fake_java.delegation_calls) == 1
            assert fake_java.delegation_calls[0]["run_id"] == run_id
            assert fake_java.delegation_calls[0]["user_jwt"] == headers["Authorization"].split()[1]
            assert "delegated-secret-token-value" not in created.text

            with db_session_factory() as session:
                run = session.get(AgentRun, run_id)
                assert run is not None
                assert run.status == "PENDING"
                assert run.trace_id == data["trace_id"]
                assert run.user_id == user_id
                assert run.store_id == store_id
                assert run.harness_version == app.state.tool_registry.harness_version
                credential = session.execute(
                    select(AgentRunCredential).where(AgentRunCredential.run_id == run_id)
                ).scalar_one()
                assert isinstance(credential.token_ciphertext, (bytes, bytearray))
                assert b"delegated-secret-token-value" not in bytes(credential.token_ciphertext)
                cipher = TokenCipher("test-encryption-key")
                assert cipher.decrypt(bytes(credential.token_ciphertext)) == "delegated-secret-token-value"
                events = session.execute(
                    select(AgentRunEvent).where(AgentRunEvent.run_id == run_id).order_by(AgentRunEvent.seq)
                ).scalars().all()
                assert [event.seq for event in events] == [1]
                assert events[0].event_type == "run.created"
                checkpoints = session.execute(
                    select(AgentCheckpoint).where(AgentCheckpoint.run_id == run_id)
                ).scalars().all()
                assert len(checkpoints) == 1
                assert checkpoints[0].version == 1
                assert checkpoints[0].state_json["roles"] == ["STORE_ADMIN", "OPS"]
                assert checkpoints[0].state_json["goal"] == "盘点低库存商品"

            # Same Idempotency-Key + same body replays same run; different body conflicts.
            replay = client.post(
                "/api/agent/runs",
                json={
                    "store_id": store_id,
                    "goal": "盘点低库存商品",
                    "conversation_id": run.conversation_id,
                },
                headers=headers,
            )
            assert replay.status_code == 202
            assert replay.json()["data"]["run_id"] == run_id
            conflict = client.post(
                "/api/agent/runs",
                json={"store_id": store_id, "goal": "different goal"},
                headers=headers,
            )
            assert conflict.status_code == 409
            assert conflict.json()["code"] == "IDEMPOTENCY_CONFLICT"

            # /chat creates a run and returns only run_id.
            chat = client.post(
                "/api/agent/chat",
                json={"store_id": store_id, "message": "帮我查看订单", "conversation_id": str(uuid.uuid4())},
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            assert chat.status_code == 202
            assert list(chat.json()["data"].keys()) == ["run_id"]
            chat_run_id = chat.json()["data"]["run_id"]
            with db_session_factory() as session:
                chat_run = session.get(AgentRun, chat_run_id)
                assert chat_run.goal == "帮我查看订单"
                assert chat_run.execution_mode == "SINGLE"

            # List, detail, trace, checkpoints.
            listed = client.get(
                f"/api/agent/runs?store_id={store_id}&page=1&page_size=20",
                headers=_auth(rsa_keypair, user_id),
            )
            assert listed.status_code == 200
            assert listed.json()["data"]["total"] == 2
            assert {item["run_id"] for item in listed.json()["data"]["items"]} == {run_id, chat_run_id}

            detail = client.get(f"/api/agent/runs/{run_id}", headers=_auth(rsa_keypair, user_id))
            assert detail.status_code == 200
            detail_data = detail.json()["data"]
            assert detail_data["status"] == "PENDING"
            assert detail_data["goal"] == "盘点低库存商品"
            assert detail_data["approvals"] == []
            assert detail_data["manual_takeover"] is False

            trace = client.get(f"/api/agent/runs/{run_id}/trace", headers=_auth(rsa_keypair, user_id))
            assert trace.status_code == 200
            assert trace.json()["data"]["model_calls"] == []
            checkpoints = client.get(
                f"/api/agent/runs/{run_id}/checkpoints", headers=_auth(rsa_keypair, user_id)
            )
            assert checkpoints.status_code == 200
            assert [item["version"] for item in checkpoints.json()["data"]["items"]] == [1]

            # Cross-store user denied by Java authz -> 403; store member allowed -> 200.
            other_user = str(uuid.uuid4())
            app.state.java_client = FakeJavaClient(denied_users={other_user})
            forbidden = client.get(f"/api/agent/runs/{run_id}", headers=_auth(rsa_keypair, other_user))
            assert forbidden.status_code == 403
            assert forbidden.json()["code"] == "CROSS_STORE_ACCESS"
            app.state.java_client = FakeJavaClient(
                roles_by_store={store_id: ["OPS"]},
                denied_users={other_user} if False else None,
            )
            # For this explicit test deny other_user via a custom fake.
            class MemberFake(FakeJavaClient):
                async def check_authz(self, **kwargs):
                    if kwargs["user_id"] == other_user:
                        from app.tools.java_client import AuthzDecision

                        return AuthzDecision(allowed=True, roles=["OPS"], store_id=store_id, user_id=other_user)
                    return await super().check_authz(**kwargs)

            app.state.java_client = MemberFake()
            allowed = client.get(f"/api/agent/runs/{run_id}", headers=_auth(rsa_keypair, other_user))
            assert allowed.status_code == 200
            assert allowed.json()["data"]["run_id"] == run_id

            # Invalid JWT -> 401.
            tampered = client.get(
                f"/api/agent/runs/{run_id}",
                headers={"Authorization": "Bearer not.a.jwt"},
            )
            assert tampered.status_code == 401
    finally:
        client.close()


def test_cancel_semantics_and_resume_manual(
    runtime_settings, rsa_keypair, db_engine, db_session_factory
) -> None:
    user_id = str(uuid.uuid4())
    store_id = str(uuid.uuid4())
    fake_java = FakeJavaClient()
    app, client = _build_client(runtime_settings, fake_java)
    try:
        with client:
            created = client.post(
                "/api/agent/runs",
                json={"store_id": store_id, "goal": "取消测试"},
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            run_id = created.json()["data"]["run_id"]
            cancel_headers = {**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()}
            cancelled = client.post(f"/api/agent/runs/{run_id}/cancel", headers=cancel_headers)
            assert cancelled.status_code == 200
            cancel_data = cancelled.json()["data"]
            assert cancel_data["status"] == "CANCELLED"
            assert cancel_data["executed_actions"] == []
            assert cancel_data["unrollbackable_actions"] == []

            with db_session_factory() as session:
                run = session.get(AgentRun, run_id)
                assert run.status == "CANCELLED"
                assert run.terminal_reason == "USER_CANCELLED"
                events_before = session.execute(
                    select(AgentRunEvent).where(AgentRunEvent.run_id == run_id)
                ).scalars().all()
                assert events_before[-1].payload_json["to"] == "CANCELLED"
                checkpoints = session.execute(
                    select(AgentCheckpoint).where(AgentCheckpoint.run_id == run_id).order_by(AgentCheckpoint.version)
                ).scalars().all()
                assert [cp.version for cp in checkpoints] == [1, 2]

            replay = client.post(f"/api/agent/runs/{run_id}/cancel", headers=cancel_headers)
            assert replay.status_code == 200
            assert replay.json()["data"]["status"] == "CANCELLED"
            with db_session_factory() as session:
                assert len(
                    session.execute(select(AgentRunEvent).where(AgentRunEvent.run_id == run_id)).scalars().all()
                ) == len(events_before)
                # Cancel response derives executed/unrollbackable actions from persisted write tool calls.
                executed_run_id = created.json()["data"]["run_id"]

            # Executed write tool call is reported as unrollbackable on cancel.
            second = client.post(
                "/api/agent/runs",
                json={"store_id": store_id, "goal": "取消已执行动作"},
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            second_id = second.json()["data"]["run_id"]
            now = utc_now()
            with db_session_factory() as session:
                session.add(
                    AgentToolCall(
                        id=new_uuid7_str(),
                        run_id=second_id,
                        step_no=0,
                        agent_name=None,
                        tool_name="propose_product_publish",
                        call_id="call-write",
                        idempotency_key=f"{second_id}:call-write",
                        args_hash="0" * 64,
                        args_json_redacted={"product_id": str(uuid.uuid4())},
                        result_json_redacted={"data": {}, "message": "ok"},
                        status="OK",
                        error_code=None,
                        approval_id="55555555-5555-7555-8555-555555555555",
                        duration_ms=5,
                        finished_at=now,
                        created_at=now,
                        updated_at=now,
                    )
                )
                session.commit()
            cancel_second = client.post(
                f"/api/agent/runs/{second_id}/cancel",
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            assert cancel_second.status_code == 200
            action_data = cancel_second.json()["data"]
            assert len(action_data["executed_actions"]) == 1
            assert action_data["executed_actions"][0]["action_type"] == "PUBLISH_PRODUCT"
            assert action_data["unrollbackable_actions"] == action_data["executed_actions"]

            # Terminal non-cancelled run cannot be cancelled.
            third = client.post(
                "/api/agent/runs",
                json={"store_id": store_id, "goal": "已成功"},
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            third_id = third.json()["data"]["run_id"]
            with db_session_factory() as session:
                run3 = session.get(AgentRun, third_id)
                run3.status = "SUCCEEDED"
                session.commit()
            conflict = client.post(
                f"/api/agent/runs/{third_id}/cancel",
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            assert conflict.status_code == 409
            assert conflict.json()["code"] == "STATE_CONFLICT"

            # Manual resume from WAITING_APPROVAL resolves waits and sets RESUMING.
            fourth = client.post(
                "/api/agent/runs",
                json={"store_id": store_id, "goal": "等待恢复"},
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            fourth_id = fourth.json()["data"]["run_id"]
            approval_id = str(uuid.uuid4())
            now = utc_now()
            with db_session_factory() as session:
                run4 = session.get(AgentRun, fourth_id)
                run4.status = "WAITING_APPROVAL"
                run4.progress = 50
                session.add(
                    AgentRunWait(
                        id=new_uuid7_str(),
                        run_id=fourth_id,
                        wait_type="APPROVAL",
                        event_type="approval.decided",
                        correlation_key=approval_id,
                        status="WAITING",
                        expires_at=now + timedelta(hours=24),
                        resolved_at=None,
                        created_at=now,
                        updated_at=now,
                    )
                )
                checkpoint = session.execute(
                    select(AgentCheckpoint).where(AgentCheckpoint.run_id == fourth_id)
                ).scalar_one()
                state = dict(checkpoint.state_json)
                state["pending_approval"] = {
                    "tool_name": "propose_purchase_order",
                    "call_id": "call-wait",
                    "action_type": "CREATE_PURCHASE_ORDER",
                    "approval_id": approval_id,
                }
                checkpoint.state_json = state
                session.commit()
            resumed = client.post(
                f"/api/agent/runs/{fourth_id}/resume",
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            assert resumed.status_code == 202
            assert resumed.json()["data"]["status"] == "RESUMING"
            with db_session_factory() as session:
                wait = session.execute(
                    select(AgentRunWait).where(AgentRunWait.run_id == fourth_id)
                ).scalar_one()
                assert wait.status == "RESOLVED"
                assert wait.resolved_at is not None
            idempotent_resume = client.post(
                f"/api/agent/runs/{fourth_id}/resume",
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            assert idempotent_resume.status_code == 202
            assert idempotent_resume.json()["data"]["status"] == "RESUMING"
    finally:
        client.close()


def _mark_pending_approval(db_session_factory, run_id: str, approval_id: str) -> None:
    now = utc_now()
    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        run.status = "WAITING_APPROVAL"
        run.progress = 50
        session.add(
            AgentRunWait(
                id=new_uuid7_str(),
                run_id=run_id,
                wait_type="APPROVAL",
                event_type="approval.decided",
                correlation_key=approval_id,
                status="WAITING",
                expires_at=now + timedelta(hours=24),
                resolved_at=None,
                created_at=now,
                updated_at=now,
            )
        )
        checkpoint = session.execute(
            select(AgentCheckpoint)
            .where(AgentCheckpoint.run_id == run_id)
            .order_by(AgentCheckpoint.version.desc())
            .limit(1)
        ).scalar_one()
        state = dict(checkpoint.state_json)
        state["pending_approval"] = {
            "tool_name": "propose_purchase_order",
            "call_id": "call-pending",
            "action_type": "CREATE_PURCHASE_ORDER",
            "approval_id": approval_id,
            "wait_id": None,
        }
        checkpoint.state_json = state
        session.commit()


def _latest_checkpoint_and_last_event(db_session_factory, run_id: str):
    with db_session_factory() as session:
        checkpoint = session.execute(
            select(AgentCheckpoint)
            .where(AgentCheckpoint.run_id == run_id)
            .order_by(AgentCheckpoint.version.desc())
            .limit(1)
        ).scalar_one()
        event = session.execute(
            select(AgentRunEvent)
            .where(AgentRunEvent.run_id == run_id)
            .order_by(AgentRunEvent.seq.desc())
            .limit(1)
        ).scalar_one()
        wait = session.execute(
            select(AgentRunWait).where(AgentRunWait.run_id == run_id)
        ).scalar_one_or_none()
        return dict(checkpoint.state_json), dict(event.payload_json), wait


def test_cancel_pending_approval_calls_java_cancel_and_records_result(
    runtime_settings, rsa_keypair, db_engine, db_session_factory
) -> None:
    user_id = str(uuid.uuid4())
    store_id = str(uuid.uuid4())
    fake_java = FakeJavaClient()
    app, client = _build_client(runtime_settings, fake_java)
    try:
        with client:
            created = client.post(
                "/api/agent/runs",
                json={"store_id": store_id, "goal": "取消审批中的 Run"},
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            run_id = created.json()["data"]["run_id"]
            approval_id = str(uuid.uuid4())
            _mark_pending_approval(db_session_factory, run_id, approval_id)
            headers = {**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()}
            cancelled = client.post(f"/api/agent/runs/{run_id}/cancel", headers=headers)
            assert cancelled.status_code == 200
            assert cancelled.json()["data"]["status"] == "CANCELLED"
            assert "delegated-secret-token-value" not in cancelled.text
            assert approval_id not in cancelled.text
            assert len(fake_java.approval_cancel_calls) == 1
            call = fake_java.approval_cancel_calls[0]
            expected_key = f"cancel:{run_id}:{approval_id}"
            assert call["approval_id"] == approval_id
            assert call["run_id"] == run_id
            assert call["delegated_token"] == "delegated-secret-token-value"
            assert call["idempotency_key"] == expected_key
            assert call["trace_id"] == cancelled.headers["x-trace-id"]
            assert call["reason"]

            state, event_payload, wait = _latest_checkpoint_and_last_event(db_session_factory, run_id)
            result = state["approval_cancel_result"]
            assert result["approval_id"] == approval_id
            assert result["idempotency_key"] == expected_key
            assert result["attempted"] is True
            assert result["status"] == "CANCELLED"
            assert result["executed"] is False
            assert result["error_code"] is None
            assert result["http_status"] == 200
            assert state["pending_approval"] is None
            assert event_payload["approval_cancel_result"] == result
            assert wait is not None and wait.status == "CANCELLED"
            with db_session_factory() as session:
                run = session.get(AgentRun, run_id)
                assert run.status == "CANCELLED"
                assert run.terminal_reason == "USER_CANCELLED"

            # Already cancelled: no additional external call or event/checkpoint.
            with db_session_factory() as session:
                event_count = len(
                    session.execute(
                        select(AgentRunEvent).where(AgentRunEvent.run_id == run_id)
                    ).scalars().all()
                )
            replay = client.post(
                f"/api/agent/runs/{run_id}/cancel",
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            assert replay.status_code == 200
            assert replay.json()["data"]["status"] == "CANCELLED"
            assert len(fake_java.approval_cancel_calls) == 1
            with db_session_factory() as session:
                assert len(
                    session.execute(
                        select(AgentRunEvent).where(AgentRunEvent.run_id == run_id)
                    ).scalars().all()
                ) == event_count
    finally:
        client.close()


def test_cancel_continues_when_java_cancel_conflicts_or_network_fails(
    runtime_settings, rsa_keypair, db_engine, db_session_factory
) -> None:
    user_id = str(uuid.uuid4())
    store_id = str(uuid.uuid4())
    failure_cases = [
        (JavaClientError("APPROVAL_CONSUMED", "approval already consumed", http_status=409, stage="approval_cancel"), "APPROVAL_CONSUMED", 409),
        (JavaClientError("STATE_CONFLICT", "approval not cancellable", http_status=409, stage="approval_cancel"), "STATE_CONFLICT", 409),
        (RuntimeError("network down delegated-secret-token-value"), "INTERNAL_ERROR", None),
    ]
    app, client = _build_client(runtime_settings, FakeJavaClient())
    try:
        with client:
            for error, expected_code, expected_http in failure_cases:
                fake_java = FakeJavaClient(approval_cancel_error=error)
                app.state.java_client = fake_java
                created = client.post(
                    "/api/agent/runs",
                    json={"store_id": store_id, "goal": "取消失败兜底"},
                    headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
                )
                run_id = created.json()["data"]["run_id"]
                approval_id = str(uuid.uuid4())
                _mark_pending_approval(db_session_factory, run_id, approval_id)
                cancelled = client.post(
                    f"/api/agent/runs/{run_id}/cancel",
                    headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
                )
                assert cancelled.status_code == 200
                assert cancelled.json()["data"]["status"] == "CANCELLED"
                assert "delegated-secret-token-value" not in cancelled.text
                assert approval_id not in cancelled.text
                state, event_payload, wait = _latest_checkpoint_and_last_event(db_session_factory, run_id)
                result = state["approval_cancel_result"]
                assert result["attempted"] is True
                assert result["status"] == "FAILED"
                assert result["error_code"] == expected_code
                assert result["http_status"] == expected_http
                assert result["idempotency_key"] == f"cancel:{run_id}:{approval_id}"
                assert "delegated-secret-token-value" not in str(result)
                assert event_payload["approval_cancel_result"] == result
                assert wait is not None and wait.status == "CANCELLED"
                with db_session_factory() as session:
                    run = session.get(AgentRun, run_id)
                    assert run.status == "CANCELLED"
                    assert run.terminal_reason == "USER_CANCELLED"
    finally:
        client.close()


def test_cancel_without_pending_approval_skips_java_cancel(
    runtime_settings, rsa_keypair, db_engine, db_session_factory
) -> None:
    user_id = str(uuid.uuid4())
    store_id = str(uuid.uuid4())
    fake_java = FakeJavaClient()
    app, client = _build_client(runtime_settings, fake_java)
    try:
        with client:
            created = client.post(
                "/api/agent/runs",
                json={"store_id": store_id, "goal": "无待审批"},
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            run_id = created.json()["data"]["run_id"]
            cancelled = client.post(
                f"/api/agent/runs/{run_id}/cancel",
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            assert cancelled.status_code == 200
            assert cancelled.json()["data"]["status"] == "CANCELLED"
            assert fake_java.approval_cancel_calls == []
            state, event_payload, _ = _latest_checkpoint_and_last_event(db_session_factory, run_id)
            assert state["approval_cancel_result"] is None
            assert event_payload["approval_cancel_result"] is None
    finally:
        client.close()


def test_sse_replay_and_trace_after_worker_success(
    runtime_settings, rsa_keypair, db_engine, db_session_factory
) -> None:
    user_id = str(uuid.uuid4())
    store_id = str(uuid.uuid4())
    fake_java = FakeJavaClient()
    app, client = _build_client(runtime_settings, fake_java, script=[FakeTurn(kind="text", content="最终答复")])
    try:
        with client:
            created = client.post(
                "/api/agent/runs",
                json={"store_id": store_id, "goal": "生成总结"},
                headers={**_auth(rsa_keypair, user_id), "Idempotency-Key": _idem()},
            )
            run_id = created.json()["data"]["run_id"]
            registry = app.state.tool_registry
            worker = RuntimeWorker(
                settings=runtime_settings,
                session_factory=db_session_factory,
                registry=registry,
                java_client=fake_java,
                model_gateway=app.state.model_gateway,
            )
            import asyncio

            processed = asyncio.run(worker.run_once())
            assert processed == run_id

            detail = client.get(f"/api/agent/runs/{run_id}", headers=_auth(rsa_keypair, user_id))
            assert detail.status_code == 200
            assert detail.json()["data"]["status"] == "SUCCEEDED"
            assert detail.json()["data"]["result_summary"]["content"] == "最终答复"

            sse = client.get(f"/api/agent/runs/{run_id}/events", headers=_auth(rsa_keypair, user_id))
            assert sse.status_code == 200
            assert sse.headers["content-type"].startswith("text/event-stream")
            blocks = [block for block in sse.text.strip().split("\n\n") if block.strip()]
            assert len(blocks) >= 4
            event_ids: list[str] = []
            event_names: list[str] = []
            seqs: list[int] = []
            for block in blocks:
                lines = block.splitlines()
                fields = {}
                for line in lines:
                    key, _, value = line.partition(": ")
                    fields[key] = value
                event_ids.append(fields["id"])
                event_names.append(fields["event"])
                import json

                data = json.loads(fields["data"])
                seqs.append(data["seq"])
                assert data["event_id"] == fields["id"]
                assert data["event_type"] == fields["event"]
                assert data["run_id"] == run_id
                assert data["occurred_at"].endswith("Z")
            assert seqs == list(range(1, len(seqs) + 1))
            assert event_names[0] == "run.created"
            assert "run.completed" in event_names

            replay = client.get(
                f"/api/agent/runs/{run_id}/events",
                headers={**_auth(rsa_keypair, user_id), "Last-Event-ID": event_ids[1]},
            )
            assert replay.status_code == 200
            replay_blocks = [block for block in replay.text.strip().split("\n\n") if block.strip()]
            assert len(replay_blocks) == len(blocks) - 2

            trace = client.get(f"/api/agent/runs/{run_id}/trace", headers=_auth(rsa_keypair, user_id))
            assert trace.status_code == 200
            trace_data = trace.json()["data"]
            assert len(trace_data["model_calls"]) == 1
            assert trace_data["model_calls"][0]["status"] == "OK"
            assert trace_data["totals"]["input_tokens"] > 0
            check_ids = {item["check_id"]: item["passed"] for item in trace_data["verifications"]}
            assert check_ids.get("final_response_present") is True
            assert check_ids.get("no_ungrounded_completion_claim") is True
            assert trace_data["verifications"][-1]["passed"] is True

            checkpoints = client.get(
                f"/api/agent/runs/{run_id}/checkpoints", headers=_auth(rsa_keypair, user_id)
            )
            versions = [item["version"] for item in checkpoints.json()["data"]["items"]]
            assert versions == list(range(1, len(versions) + 1))
            assert len(versions) >= 3
    finally:
        client.close()
