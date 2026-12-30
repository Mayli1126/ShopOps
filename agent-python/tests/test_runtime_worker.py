from __future__ import annotations

import uuid
from datetime import timedelta

import pytest
from sqlalchemy import select

from app.core.auth import AuthenticatedUser
from app.core.ids import new_uuid7_str
from app.model_gateway.contracts import FakeTurn, ToolCallRequest
from app.model_gateway.fake import FakeModelProvider
from app.model_gateway.gateway import ModelGateway
from app.models.entities import (
    AgentCheckpoint,
    AgentModelCall,
    AgentRun,
    AgentRunCredential,
    AgentRunEvent,
    AgentRunWait,
    AgentToolCall,
)
from app.runtime.credentials import token_cipher_from_settings
from app.runtime.run_service import RunService
from app.runtime.scheduler import RuntimeScheduler
from app.runtime.time_utils import utc_now
from app.runtime.worker import RuntimeWorker
from app.schemas.runtime import RunCreateRequest
from app.tools.contracts import ToolInvokeResult
from app.tools.java_client import JavaClientError
from app.tools.registry import load_tool_registry
from tests.runtime_helpers import FakeJavaClient

STORE_ID = "aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa"
USER_ID = "bbbbbbbb-bbbb-7bbb-8bbb-bbbbbbbbbbbb"
SKU_ID = "cccccccc-cccc-7ccc-8ccc-cccccccccccc"
PRODUCT_ID = "dddddddd-dddd-7ddd-8ddd-dddddddddddd"


async def _create_run(
    runtime_settings,
    session_factory,
    java_client,
    *,
    goal: str = "测试目标",
    store_id: str = STORE_ID,
    user_id: str = USER_ID,
):
    registry = load_tool_registry()
    with session_factory() as session:
        service = RunService(
            settings=runtime_settings,
            registry=registry,
            java_client=java_client,
            token_cipher=token_cipher_from_settings(runtime_settings),
        )
        run, _ = await service.create_run(
            session,
            user=AuthenticatedUser(user_id=user_id, platform_role=None, claims={}),
            user_jwt="user-access-jwt",
            trace_id=new_uuid7_str(),
            idempotency_key=f"idem-{uuid.uuid4()}",
            request=RunCreateRequest(store_id=uuid.UUID(store_id), goal=goal),
        )
        return run.id


def _worker(runtime_settings, session_factory, java_client, script=None):
    registry = load_tool_registry()
    provider = FakeModelProvider(script=script)
    gateway = ModelGateway(provider)
    return RuntimeWorker(
        settings=runtime_settings,
        session_factory=session_factory,
        registry=registry,
        java_client=java_client,
        model_gateway=gateway,
    )


@pytest.mark.asyncio
async def test_worker_run_success_persists_model_calls_events_and_checkpoints(
    runtime_settings, db_session_factory
) -> None:
    java = FakeJavaClient()
    run_id = await _create_run(runtime_settings, db_session_factory, java)
    worker = _worker(runtime_settings, db_session_factory, java)
    processed = await worker.run_once()
    assert processed == run_id
    assert await worker.run_once() is None

    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        assert run.status == "SUCCEEDED"
        assert run.terminal_reason == "TASK_COMPLETED"
        assert run.progress == 100
        assert run.started_at is not None and run.finished_at is not None
        assert run.token_input > 0 and run.token_output > 0
        model_calls = session.execute(
            select(AgentModelCall).where(AgentModelCall.run_id == run_id)
        ).scalars().all()
        assert len(model_calls) == 1
        assert model_calls[0].status == "OK"
        assert model_calls[0].step_no == 0
        assert model_calls[0].provider == "fake"
        events = session.execute(
            select(AgentRunEvent).where(AgentRunEvent.run_id == run_id).order_by(AgentRunEvent.seq)
        ).scalars().all()
        assert [event.seq for event in events] == list(range(1, len(events) + 1))
        assert events[0].event_type == "run.created"
        assert events[-1].event_type == "run.completed"
        checkpoints = session.execute(
            select(AgentCheckpoint).where(AgentCheckpoint.run_id == run_id).order_by(AgentCheckpoint.version)
        ).scalars().all()
        assert [cp.version for cp in checkpoints] == list(range(1, len(checkpoints) + 1))
        latest = checkpoints[-1]
        assert latest.node == "completed"
        assert latest.state_json["result_summary"]["content"]
        assert latest.state_json.get("lease_until_epoch") is None
        assert "delegated-secret-token-value" not in str(latest.state_json)


@pytest.mark.asyncio
async def test_worker_tool_call_native_generate_listing_then_final(runtime_settings, db_session_factory) -> None:
    java = FakeJavaClient()
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal="生成 listing 建议")
    script = [
        FakeTurn(
            kind="tool_calls",
            content="",
            tool_calls=[
                ToolCallRequest(
                    call_id="call-listing-1",
                    name="generate_listing",
                    arguments={"product_id": PRODUCT_ID, "style": "专业"},
                )
            ],
        ),
        FakeTurn(kind="text", content="已生成文案建议"),
    ]
    worker = _worker(runtime_settings, db_session_factory, java, script)
    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        assert run.status == "SUCCEEDED"
        tool_rows = session.execute(
            select(AgentToolCall).where(AgentToolCall.run_id == run_id)
        ).scalars().all()
        assert len(tool_rows) == 1
        row = tool_rows[0]
        assert row.tool_name == "generate_listing"
        assert row.status == "OK"
        assert row.args_hash and len(row.args_hash) == 64
        assert row.result_json_redacted["data"]["persisted"] is False
        assert row.idempotency_key == f"{run_id}:call-listing-1"
        assert java.tool_calls == []
        model_calls = session.execute(
            select(AgentModelCall).where(AgentModelCall.run_id == run_id).order_by(AgentModelCall.step_no)
        ).scalars().all()
        assert [row.step_no for row in model_calls] == [0, 1]
        events = session.execute(
            select(AgentRunEvent).where(AgentRunEvent.run_id == run_id).order_by(AgentRunEvent.seq)
        ).scalars().all()
        event_types = [event.event_type for event in events]
        assert "tool.call" in event_types
        assert "tool.result" in event_types


@pytest.mark.asyncio
async def test_worker_hitl_wait_event_resume_and_duplicate_event_idempotency(
    runtime_settings, db_session_factory
) -> None:
    approval_id = str(uuid.uuid4())
    java = FakeJavaClient(
        tool_results={
            "propose_purchase_order": ToolInvokeResult(
                status="WAITING_HUMAN",
                approval_id=approval_id,
                message="approval required",
            )
        }
    )
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal="补货")
    script = [
        FakeTurn(
            kind="tool_calls",
            content="",
            tool_calls=[
                ToolCallRequest(
                    call_id="call-po-1",
                    name="propose_purchase_order",
                    arguments={"sku_id": SKU_ID, "quantity": 5, "supplier": "供应商A", "expected_at": "2026-12-31T00:00:00Z"},
                )
            ],
        ),
        FakeTurn(kind="text", content="补货申请已处理"),
    ]
    worker = _worker(runtime_settings, db_session_factory, java, script)
    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        assert run.status == "WAITING_APPROVAL"
        assert run.progress >= 50
        wait = session.execute(select(AgentRunWait).where(AgentRunWait.run_id == run_id)).scalar_one()
        assert wait.wait_type == "APPROVAL"
        assert wait.event_type == "approval.decided"
        assert wait.correlation_key == approval_id
        assert wait.status == "WAITING"
        tool_row = session.execute(
            select(AgentToolCall).where(AgentToolCall.run_id == run_id)
        ).scalar_one()
        assert tool_row.status == "WAITING_HUMAN"
        assert tool_row.approval_id == approval_id
        assert len(java.tool_calls) == 1
        assert len(
            session.execute(select(AgentModelCall).where(AgentModelCall.run_id == run_id)).scalars().all()
        ) == 1
    # No duplicate execution when worker runs while WAITING.
    assert await worker.run_once() is None

    from app.runtime.events import RuntimeEventConsumer

    consumer = RuntimeEventConsumer(session_factory=db_session_factory)
    envelope = {
        "event_id": str(uuid.uuid4()),
        "event_type": "approval.executed",
        "occurred_at": "2026-12-27T10:00:00Z",
        "trace_id": str(uuid.uuid4()),
        "store_id": STORE_ID,
        "aggregate_type": "APPROVAL",
        "aggregate_id": approval_id,
        "aggregate_version": 1,
        "payload": {
            "approval_id": approval_id,
            "action_type": "CREATE_PURCHASE_ORDER",
            "biz_type": "PURCHASE_ORDER",
            "biz_id": str(uuid.uuid4()),
        },
    }
    assert consumer.handle_envelope(envelope) is True
    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        assert run.status == "RESUMING"
        wait = session.execute(select(AgentRunWait).where(AgentRunWait.run_id == run_id)).scalar_one()
        assert wait.status == "RESOLVED" and wait.resolved_at is not None
        event_count = len(
            session.execute(select(AgentRunEvent).where(AgentRunEvent.run_id == run_id)).scalars().all()
        )
        checkpoint_count = len(
            session.execute(select(AgentCheckpoint).where(AgentCheckpoint.run_id == run_id)).scalars().all()
        )
    # Duplicate event applies once.
    assert consumer.handle_envelope(envelope) is False
    with db_session_factory() as session:
        assert len(
            session.execute(select(AgentRunEvent).where(AgentRunEvent.run_id == run_id)).scalars().all()
        ) == event_count
        assert len(
            session.execute(select(AgentCheckpoint).where(AgentCheckpoint.run_id == run_id)).scalars().all()
        ) == checkpoint_count

    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        assert run.status == "SUCCEEDED"
        assert len(java.tool_calls) == 1
        tool_rows = session.execute(
            select(AgentToolCall).where(AgentToolCall.run_id == run_id)
        ).scalars().all()
        assert len(tool_rows) == 1


@pytest.mark.asyncio
async def test_worker_hitl_approval_decided_rejected_continues_without_reexecution(
    runtime_settings, db_session_factory
) -> None:
    approval_id = str(uuid.uuid4())
    java = FakeJavaClient(
        tool_results={
            "propose_purchase_order": ToolInvokeResult(
                status="WAITING_HUMAN",
                approval_id=approval_id,
            )
        }
    )
    run_id = await _create_run(runtime_settings, db_session_factory, java)
    script = [
        FakeTurn(
            kind="tool_calls",
            content="",
            tool_calls=[
                ToolCallRequest(
                    call_id="call-po-2",
                    name="propose_purchase_order",
                    arguments={"sku_id": SKU_ID, "quantity": 1, "supplier": "供应商A", "expected_at": "2026-12-31T00:00:00Z"},
                )
            ],
        ),
        FakeTurn(kind="text", content="审批被拒绝，已停止原动作"),
    ]
    worker = _worker(runtime_settings, db_session_factory, java, script)
    assert await worker.run_once() == run_id
    from app.runtime.events import RuntimeEventConsumer

    consumer = RuntimeEventConsumer(session_factory=db_session_factory)
    decided = {
        "event_id": str(uuid.uuid4()),
        "event_type": "approval.decided",
        "occurred_at": "2026-12-27T10:00:00Z",
        "trace_id": str(uuid.uuid4()),
        "store_id": STORE_ID,
        "aggregate_type": "APPROVAL",
        "aggregate_id": approval_id,
        "aggregate_version": 2,
        "payload": {
            "approval_id": approval_id,
            "approval_mode": "APPROVAL",
            "action_type": "CREATE_PURCHASE_ORDER",
            "status": "REJECTED",
        },
    }
    assert consumer.handle_envelope(decided) is True
    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        assert run.status == "SUCCEEDED"
        assert len(java.tool_calls) == 1
        latest = session.execute(
            select(AgentCheckpoint)
            .where(AgentCheckpoint.run_id == run_id)
            .order_by(AgentCheckpoint.version.desc())
            .limit(1)
        ).scalar_one()
        tool_messages = [m for m in latest.state_json["messages"] if m.get("role") == "tool"]
        assert tool_messages and "REJECTED" in tool_messages[-1]["content"]


@pytest.mark.asyncio
async def test_worker_confirmation_wait_resumes_from_approved_decision(
    runtime_settings, db_session_factory
) -> None:
    approval_id = str(uuid.uuid4())
    java = FakeJavaClient(
        tool_results={
            "contact_customer": ToolInvokeResult(status="WAITING_HUMAN", approval_id=approval_id)
        }
    )
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal="联系客户")
    script = [
        FakeTurn(
            kind="tool_calls",
            content="",
            tool_calls=[
                ToolCallRequest(
                    call_id="call-confirm-1",
                    name="contact_customer",
                    arguments={"order_id": SKU_ID, "content": "您的订单已加急处理"},
                )
            ],
        ),
        FakeTurn(kind="text", content="已确认并完成说明"),
    ]
    worker = _worker(runtime_settings, db_session_factory, java, script)
    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        assert run.status == "WAITING_CONFIRMATION"
        wait = session.execute(select(AgentRunWait).where(AgentRunWait.run_id == run_id)).scalar_one()
        assert wait.wait_type == "CONFIRMATION"
        assert wait.correlation_key == approval_id
    from app.runtime.events import RuntimeEventConsumer

    consumer = RuntimeEventConsumer(session_factory=db_session_factory)
    decided = {
        "event_id": str(uuid.uuid4()),
        "event_type": "approval.decided",
        "occurred_at": "2026-12-27T10:00:00Z",
        "trace_id": str(uuid.uuid4()),
        "store_id": STORE_ID,
        "aggregate_type": "APPROVAL",
        "aggregate_id": approval_id,
        "aggregate_version": 1,
        "payload": {
            "approval_id": approval_id,
            "approval_mode": "CONFIRMATION",
            "action_type": "CONTACT_CUSTOMER",
            "status": "APPROVED",
        },
    }
    # APPROVED decision precedes execution; Run must keep waiting until execution outcome arrives.
    assert consumer.handle_envelope(decided) is False
    with db_session_factory() as session:
        assert session.get(AgentRun, run_id).status == "WAITING_CONFIRMATION"
        assert session.execute(select(AgentRunWait).where(AgentRunWait.run_id == run_id)).scalar_one().status == "WAITING"

    executed = {
        "event_id": str(uuid.uuid4()),
        "event_type": "approval.executed",
        "occurred_at": "2026-12-27T10:00:01Z",
        "trace_id": str(uuid.uuid4()),
        "store_id": STORE_ID,
        "aggregate_type": "APPROVAL",
        "aggregate_id": approval_id,
        "aggregate_version": 2,
        "payload": {
            "approval_id": approval_id,
            "approval_mode": "CONFIRMATION",
            "action_type": "CONTACT_CUSTOMER",
            "biz_type": "ORDER",
            "biz_id": SKU_ID,
        },
    }
    assert consumer.handle_envelope(executed) is True
    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        assert session.get(AgentRun, run_id).status == "SUCCEEDED"
        assert len(java.tool_calls) == 1


@pytest.mark.asyncio
async def test_worker_reclaims_expired_lease_and_ignores_fresh_lease(
    runtime_settings, db_session_factory
) -> None:
    java = FakeJavaClient()
    run_id = await _create_run(runtime_settings, db_session_factory, java)
    now = utc_now()
    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        run.status = "RUNNING"
        run.started_at = now - timedelta(minutes=5)
        run.updated_at = now - timedelta(minutes=5)
        checkpoint = session.execute(
            select(AgentCheckpoint).where(AgentCheckpoint.run_id == run_id)
        ).scalar_one()
        state = dict(checkpoint.state_json)
        state["lease_owner"] = "dead-worker"
        state["lease_until_epoch"] = (now + timedelta(seconds=600)).timestamp()
        state["active_started_at_epoch"] = (now - timedelta(minutes=1)).timestamp()
        checkpoint.state_json = state
        session.commit()
    worker = _worker(runtime_settings, db_session_factory, java)
    # Fresh lease -> not claimable.
    assert worker.claim_next_run() is None
    with db_session_factory() as session:
        checkpoint = session.execute(
            select(AgentCheckpoint).where(AgentCheckpoint.run_id == run_id)
        ).scalar_one()
        state = dict(checkpoint.state_json)
        state["lease_until_epoch"] = (now - timedelta(seconds=1)).timestamp()
        checkpoint.state_json = state
        session.commit()
    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        assert run.status == "SUCCEEDED"


@pytest.mark.asyncio
async def test_worker_step_budget_token_budget_and_loop_detection(
    runtime_settings, db_session_factory
) -> None:
    # Step limit: 1 step allowed; tool call requires a second model call -> BUDGET_EXCEEDED.
    step_settings = runtime_settings.model_copy(update={"agent_max_steps": 1})
    java = FakeJavaClient()
    run_id = await _create_run(step_settings, db_session_factory, java, goal="步数预算")
    script = [
        FakeTurn(
            kind="tool_calls",
            content="",
            tool_calls=[
                ToolCallRequest(
                    call_id="call-budget-1",
                    name="generate_listing",
                    arguments={"product_id": PRODUCT_ID},
                )
            ],
        ),
        FakeTurn(kind="text", content="不应调用"),
    ]
    worker = _worker(step_settings, db_session_factory, java, script)
    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        assert run.status == "FAILED"
        assert run.terminal_reason == "BUDGET_EXCEEDED"
        assert run.error_code == "INTERNAL_ERROR"
        model_calls = session.execute(
            select(AgentModelCall).where(AgentModelCall.run_id == run_id)
        ).scalars().all()
        assert len(model_calls) == 1

    # Token budget exceeded immediately after model usage accounting.
    token_settings = runtime_settings.model_copy(update={"agent_max_tokens": 5})
    token_run = await _create_run(token_settings, db_session_factory, java, goal="token 预算")
    token_worker = _worker(
        token_settings,
        db_session_factory,
        java,
        [FakeTurn(kind="text", content="hi", input_tokens=10, output_tokens=10)],
    )
    assert await token_worker.run_once() == token_run
    with db_session_factory() as session:
        run = session.get(AgentRun, token_run)
        assert run.status == "FAILED"
        assert run.terminal_reason == "BUDGET_EXCEEDED"

    # Loop detection: same tool + canonical args repeated threshold times.
    loop_settings = runtime_settings.model_copy(update={"agent_loop_detection_threshold": 2})
    loop_run = await _create_run(loop_settings, db_session_factory, java, goal="循环检测")
    same_call = ToolCallRequest(
        call_id="call-loop-1",
        name="generate_listing",
        arguments={"product_id": PRODUCT_ID},
    )
    loop_script = [
        FakeTurn(kind="tool_calls", content="", tool_calls=[same_call]),
        FakeTurn(
            kind="tool_calls",
            content="",
            tool_calls=[
                ToolCallRequest(
                    call_id="call-loop-2",
                    name=same_call.name,
                    arguments=dict(same_call.arguments),
                )
            ],
        ),
        FakeTurn(kind="text", content="不应调用"),
    ]
    loop_worker = _worker(loop_settings, db_session_factory, java, loop_script)
    assert await loop_worker.run_once() == loop_run
    with db_session_factory() as session:
        run = session.get(AgentRun, loop_run)
        assert run.status == "MANUAL"
        assert run.terminal_reason == "LOOP_DETECTED"
        tool_rows = session.execute(
            select(AgentToolCall).where(AgentToolCall.run_id == loop_run)
        ).scalars().all()
        assert len(tool_rows) == 1


@pytest.mark.asyncio
async def test_worker_max_tool_calls_cost_budget_and_hitl_limit(runtime_settings, db_session_factory) -> None:
    java = FakeJavaClient()

    # Tool call count budget: only one tool call allowed.
    tool_settings = runtime_settings.model_copy(update={"agent_max_tool_calls": 1})
    tool_run = await _create_run(tool_settings, db_session_factory, java, goal="工具次数预算")
    script = [
        FakeTurn(
            kind="tool_calls",
            content="",
            tool_calls=[
                ToolCallRequest(
                    call_id="call-tool-1",
                    name="generate_listing",
                    arguments={"product_id": PRODUCT_ID},
                ),
                ToolCallRequest(
                    call_id="call-tool-2",
                    name="generate_listing",
                    arguments={"product_id": "eeeeeeee-eeee-7eee-8eee-eeeeeeeeeeee"},
                ),
            ],
        )
    ]
    worker = _worker(tool_settings, db_session_factory, java, script)
    assert await worker.run_once() == tool_run
    with db_session_factory() as session:
        run = session.get(AgentRun, tool_run)
        assert run.status == "FAILED"
        assert run.terminal_reason == "BUDGET_EXCEEDED"
        assert len(
            session.execute(select(AgentToolCall).where(AgentToolCall.run_id == tool_run)).scalars().all()
        ) == 1

    # Cost budget.
    cost_settings = runtime_settings.model_copy(update={"agent_max_cost_microcents": 5})
    cost_run = await _create_run(cost_settings, db_session_factory, java, goal="成本预算")
    cost_worker = _worker(
        cost_settings,
        db_session_factory,
        java,
        [FakeTurn(kind="text", content="hi", cost_microcents=10)],
    )
    assert await cost_worker.run_once() == cost_run
    with db_session_factory() as session:
        run = session.get(AgentRun, cost_run)
        assert run.status == "FAILED"
        assert run.terminal_reason == "BUDGET_EXCEEDED"

    # HITL request limit exceeded -> MANUAL.
    approval_id = str(uuid.uuid4())
    hitl_java = FakeJavaClient(
        tool_results={
            "propose_purchase_order": ToolInvokeResult(status="WAITING_HUMAN", approval_id=approval_id)
        }
    )
    hitl_settings = runtime_settings.model_copy(update={"agent_max_hitl_requests": 0})
    hitl_run = await _create_run(hitl_settings, db_session_factory, hitl_java, goal="HITL 预算")
    hitl_worker = _worker(
        hitl_settings,
        db_session_factory,
        hitl_java,
        [
            FakeTurn(
                kind="tool_calls",
                content="",
                tool_calls=[
                    ToolCallRequest(
                        call_id="call-hitl-limit",
                        name="propose_purchase_order",
                        arguments={"sku_id": SKU_ID, "quantity": 1, "supplier": "供应商A", "expected_at": "2026-12-31T00:00:00Z"},
                    )
                ],
            )
        ],
    )
    assert await hitl_worker.run_once() == hitl_run
    with db_session_factory() as session:
        run = session.get(AgentRun, hitl_run)
        assert run.status == "MANUAL"
        assert run.terminal_reason == "MANUAL_TAKEOVER"
        assert session.execute(select(AgentRunWait).where(AgentRunWait.run_id == hitl_run)).scalars().all() == []


@pytest.mark.asyncio
async def test_worker_delegation_error_maps_to_failed_terminal(runtime_settings, db_session_factory) -> None:
    java = FakeJavaClient(
        tool_responder=lambda **kwargs: (_ for _ in ()).throw(
            JavaClientError("DELEGATION_EXPIRED", "expired", stage="tools_invoke")
        )
    )
    run_id = await _create_run(runtime_settings, db_session_factory, java)
    script = [
        FakeTurn(
            kind="tool_calls",
            content="",
            tool_calls=[
                ToolCallRequest(
                    call_id="call-expired",
                    name="get_product",
                    arguments={"product_id": PRODUCT_ID},
                )
            ],
        ),
        FakeTurn(kind="text", content="不应调用"),
    ]
    worker = _worker(runtime_settings, db_session_factory, java, script)
    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        assert run.status == "FAILED"
        assert run.terminal_reason == "DELEGATION_EXPIRED"
        assert run.error_code == "DELEGATION_EXPIRED"


@pytest.mark.asyncio
async def test_scheduler_wait_expiry_delegation_expiry_max_hours_and_active_timeout(
    runtime_settings, db_session_factory
) -> None:
    java = FakeJavaClient()
    scheduler = RuntimeScheduler(settings=runtime_settings, session_factory=db_session_factory)

    # Wait expiry -> RESUMING with resume_event; duplicate scanner call no extra state change.
    approval_id = str(uuid.uuid4())
    wait_java = FakeJavaClient(
        tool_results={
            "propose_purchase_order": ToolInvokeResult(status="WAITING_HUMAN", approval_id=approval_id)
        }
    )
    wait_run = await _create_run(runtime_settings, db_session_factory, wait_java)
    script = [
        FakeTurn(
            kind="tool_calls",
            content="",
            tool_calls=[
                ToolCallRequest(
                    call_id="call-wait-expire",
                    name="propose_purchase_order",
                    arguments={"sku_id": SKU_ID, "quantity": 1, "supplier": "供应商A", "expected_at": "2026-12-31T00:00:00Z"},
                )
            ],
        ),
        FakeTurn(kind="text", content="审批已过期，已转人工说明"),
    ]
    worker = _worker(runtime_settings, db_session_factory, wait_java, script)
    assert await worker.run_once() == wait_run
    with db_session_factory() as session:
        wait = session.execute(select(AgentRunWait).where(AgentRunWait.run_id == wait_run)).scalar_one()
        wait.expires_at = utc_now() - timedelta(seconds=1)
        session.commit()
    counts = scheduler.run_once()
    assert counts["wait_expiry"] == 1
    with db_session_factory() as session:
        run = session.get(AgentRun, wait_run)
        assert run.status == "RESUMING"
        wait = session.execute(select(AgentRunWait).where(AgentRunWait.run_id == wait_run)).scalar_one()
        assert wait.status == "EXPIRED"
    assert scheduler.scan_wait_expiry() == 0
    assert await worker.run_once() == wait_run
    with db_session_factory() as session:
        assert session.get(AgentRun, wait_run).status == "SUCCEEDED"

    # Delegation expired -> FAILED with DELEGATION_EXPIRED.
    expired_run = await _create_run(runtime_settings, db_session_factory, java, goal="委托过期")
    with db_session_factory() as session:
        credential = session.execute(
            select(AgentRunCredential).where(AgentRunCredential.run_id == expired_run)
        ).scalar_one()
        credential.token_expires_at = utc_now() - timedelta(seconds=1)
        session.commit()
    assert scheduler.scan_delegation_expired() == 1
    with db_session_factory() as session:
        run = session.get(AgentRun, expired_run)
        assert run.status == "FAILED"
        assert run.terminal_reason == "DELEGATION_EXPIRED"
        assert run.error_code == "DELEGATION_EXPIRED"

    # Max lifecycle hours -> FAILED TIMEOUT.
    old_run = await _create_run(runtime_settings, db_session_factory, java, goal="超生命周期")
    with db_session_factory() as session:
        run = session.get(AgentRun, old_run)
        run.created_at = utc_now() - timedelta(hours=49)
        session.commit()
    assert scheduler.scan_max_run_hours() == 1
    with db_session_factory() as session:
        run = session.get(AgentRun, old_run)
        assert run.status == "FAILED"
        assert run.terminal_reason == "TIMEOUT"

    # Active timeout on RUNNING run -> FAILED TIMEOUT.
    active_run = await _create_run(runtime_settings, db_session_factory, java, goal="活跃超时")
    with db_session_factory() as session:
        run = session.get(AgentRun, active_run)
        run.status = "RUNNING"
        checkpoint = session.execute(
            select(AgentCheckpoint)
            .where(AgentCheckpoint.run_id == active_run)
            .order_by(AgentCheckpoint.version.desc())
            .limit(1)
        ).scalar_one()
        state = dict(checkpoint.state_json)
        state["active_started_at_epoch"] = (utc_now() - timedelta(seconds=2000)).timestamp()
        checkpoint.state_json = state
        session.commit()
    assert scheduler.scan_active_timeouts() == 1
    with db_session_factory() as session:
        run = session.get(AgentRun, active_run)
        assert run.status == "FAILED"
        assert run.terminal_reason == "TIMEOUT"
