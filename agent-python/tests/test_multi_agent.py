from __future__ import annotations

import json
import uuid
from datetime import timedelta
from typing import Any

import pytest
from sqlalchemy import select

from app.core.auth import AuthenticatedUser
from app.core.ids import new_uuid7_str
from app.model_gateway.contracts import FakeTurn, ModelRequest
from app.model_gateway.fake import FakeModelProvider
from app.model_gateway.gateway import ModelGateway
from app.multi_agent.conflict import resolve_conflicts
from app.multi_agent.reviewer import deterministic_review
from app.models.entities import (
    AgentCheckpoint,
    AgentModelCall,
    AgentRun,
    AgentRunEvent,
    AgentRunWait,
    AgentToolCall,
)
from app.rag.embeddings import FakeEmbedder
from app.routing import detect_domains
from app.runtime.credentials import token_cipher_from_settings
from app.runtime.events import RuntimeEventConsumer
from app.runtime.run_service import RunService
from app.runtime.time_utils import utc_now
from app.runtime.worker import RuntimeWorker
from app.schemas.runtime import RunCreateRequest
from app.tools.contracts import ToolInvokeResult
from app.tools.gateway import ToolGateway
from app.tools.native import NativeToolExecutor
from app.tools.registry import load_tool_registry
from tests.runtime_helpers import FakeJavaClient, InMemoryToolCallStore

STORE_ID = "aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa"
USER_ID = "bbbbbbbb-bbbb-7bbb-8bbb-bbbbbbbbbbbb"
PRODUCT_ID = "44444444-4444-7444-8444-444444444444"
SKU_ID = "55555555-5555-7555-8555-555555555555"
CAMPAIGN_ID = "66666666-6666-7666-8666-666666666666"
TICKET_ID = "77777777-7777-7777-8777-777777777777"
COUPON_ID = "88888888-8888-7888-8888-888888888888"
APPROVAL_PRODUCT = "11111111-1111-7111-8111-111111111111"
APPROVAL_INVENTORY = "22222222-2222-7222-8222-222222222222"


class FakeKnowledge:
    def __init__(self) -> None:
        self.embedder = FakeEmbedder(model_name="fake-multi", dimension=128)

    async def search(self, *, query: str, store_id: str | None = None, doc_type: str | None = None, top_k: int | None = None):
        return []


async def _create_run(
    settings,
    session_factory,
    java: FakeJavaClient,
    goal: str,
    *,
    execution_mode: str | None = "MULTI",
    model_gateway: ModelGateway | None = None,
) -> str:
    with session_factory() as session:
        service = RunService(
            settings=settings,
            registry=load_tool_registry(),
            java_client=java,
            token_cipher=token_cipher_from_settings(settings),
            model_gateway=model_gateway,
        )
        run, _ = await service.create_run(
            session,
            user=AuthenticatedUser(user_id=USER_ID, platform_role=None, claims={}),
            user_jwt="user-jwt",
            trace_id=new_uuid7_str(),
            idempotency_key=f"idem-{uuid.uuid4()}",
            request=RunCreateRequest(
                store_id=uuid.UUID(STORE_ID), goal=goal, execution_mode=execution_mode
            ),
        )
        return run.id


def _worker(
    settings,
    session_factory,
    java: FakeJavaClient,
    *,
    model_gateway: ModelGateway | None = None,
) -> RuntimeWorker:
    return RuntimeWorker(
        settings=settings,
        session_factory=session_factory,
        registry=load_tool_registry(),
        java_client=java,
        model_gateway=model_gateway or ModelGateway(FakeModelProvider(script=[])),
        knowledge_service=FakeKnowledge(),
    )


def _state(session_factory, run_id: str) -> dict[str, Any]:
    with session_factory() as session:
        checkpoint = session.execute(
            select(AgentCheckpoint)
            .where(AgentCheckpoint.run_id == run_id)
            .order_by(AgentCheckpoint.version.desc())
            .limit(1)
        ).scalar_one()
        state = dict(checkpoint.state_json)
        state["_run_status"] = session.get(AgentRun, run_id).status
        return state


def _envelope(event_type: str, approval_id: str, payload: dict[str, Any] | None = None) -> dict[str, Any]:
    body = {"approval_id": approval_id}
    if payload:
        body.update(payload)
    return {
        "event_id": str(uuid.uuid4()),
        "event_type": event_type,
        "occurred_at": "2026-12-28T10:00:00Z",
        "trace_id": str(uuid.uuid4()),
        "store_id": STORE_ID,
        "aggregate_type": "APPROVAL",
        "aggregate_id": approval_id,
        "aggregate_version": 1,
        "payload": body,
    }


async def _resume(session_factory, worker: RuntimeWorker, envelope: dict[str, Any], run_id: str) -> None:
    consumer = RuntimeEventConsumer(session_factory=session_factory)
    assert consumer.handle_envelope(envelope) is True
    assert await worker.run_once() == run_id


def _read_goal() -> str:
    return (
        f"跨域分析：商品合规分析（商品 {PRODUCT_ID}）、库存 SKU {SKU_ID} "
        f"与广告活动 {CAMPAIGN_ID} 在 2026-12-01 到 2026-12-07 的表现"
    )


def _structured_turn(payload: dict[str, Any]) -> FakeTurn:
    return FakeTurn(kind="structured", structured_output=payload)


@pytest.mark.asyncio
async def test_multi_agent_parent_child_trace_budget_and_read_only_experts(
    runtime_settings, db_session_factory
) -> None:
    def responder(**kwargs):
        name = kwargs["tool_name"]
        if name == "get_product":
            return ToolInvokeResult(status="OK", data={"id": PRODUCT_ID, "title": "保温杯", "status": "ONLINE"})
        if name == "get_inventory":
            return ToolInvokeResult(status="OK", data={"sku_id": SKU_ID, "on_hand": 10, "available": 8, "reserved": 1})
        if name == "query_ad_performance":
            return ToolInvokeResult(status="OK", data={"impressions": 1000, "clicks": 50, "spend_cents": 5000, "roas": 2.1})
        return None

    java = FakeJavaClient(roles_by_store={STORE_ID: ["STORE_ADMIN", "OPS"]}, tool_responder=responder)
    goal = _read_goal()
    assert set(detect_domains(goal)) == {"product", "inventory", "ads"}
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal, execution_mode="MULTI")
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        parent = session.get(AgentRun, run_id)
        assert parent.status == "SUCCEEDED"
        assert parent.execution_mode == "MULTI"
        assert parent.agent_name == "supervisor"
        children = session.execute(
            select(AgentRun).where(AgentRun.parent_run_id == run_id).order_by(AgentRun.created_at.asc())
        ).scalars().all()
        assert {child.agent_name for child in children} == {
            "product_expert", "inventory_expert", "ads_expert"
        }
        for child in children:
            assert child.parent_run_id == run_id
            assert child.execution_mode == "MULTI"
            assert child.status == "SUCCEEDED"
            assert child.trace_id == parent.trace_id
            child_state = _state(db_session_factory, child.id)
            assert child_state["workflow"] == "multi_expert"
            assert child_state["expert_result"]
            assert set(child_state["expert_result"].keys()) == {
                "conclusion", "evidence_ids", "suggested_actions", "risk_level", "confidence", "open_issues"
            }
            assert child_state["allowed_tools"]
            for tool_name in child_state["allowed_tools"]:
                tool = load_tool_registry().get(tool_name)
                assert tool is not None and tool.access_type in {"read", "compute"} and tool.hitl_mode == "NONE"
            events = session.execute(
                select(AgentRunEvent).where(AgentRunEvent.run_id == child.id).order_by(AgentRunEvent.seq)
            ).scalars().all()
            assert any(event.event_type == "run.created" for event in events)
            assert any(
                event.event_type == "agent.step" and event.payload_json.get("stage") == "expert_result"
                for event in events
            )
            assert any(event.event_type == "tool.call" for event in events)

        # No expert write calls exist; all expert tools are ledgered under child runs with agent_name.
        child_ids = [child.id for child in children]
        child_tools = session.execute(
            select(AgentToolCall).where(AgentToolCall.run_id.in_(child_ids))
        ).scalars().all()
        assert child_tools
        assert all(row.agent_name in {"product_expert", "inventory_expert", "ads_expert"} for row in child_tools)
        assert all(
            load_tool_registry().get(row.tool_name).access_type in {"read", "compute"} for row in child_tools
        )
        parent_writes = session.execute(
            select(AgentToolCall).where(AgentToolCall.run_id == run_id)
        ).scalars().all()
        assert all(
            load_tool_registry().get(row.tool_name).access_type != "write" for row in parent_writes
        )

        # Parent budget fields aggregate supervisor + expert model usage and match trace totals.
        model_rows = session.execute(
            select(AgentModelCall).where(
                AgentModelCall.run_id.in_([run_id, *child_ids])
            )
        ).scalars().all()
        assert {row.agent_name for row in model_rows} >= {
            "supervisor", "reviewer", "product_expert", "inventory_expert", "ads_expert"
        }
        assert parent.token_input == sum(row.input_tokens for row in model_rows)
        assert parent.token_output == sum(row.output_tokens for row in model_rows)
        assert parent.cost_microcents == sum(row.cost_microcents for row in model_rows)
        for child in children:
            child_rows = [row for row in model_rows if row.run_id == child.id]
            assert child_rows
            assert all(row.agent_name == child.agent_name for row in child_rows)

        state = _state(db_session_factory, run_id)
        summary = state["result_summary"]
        assert state["_run_status"] == "SUCCEEDED"
        assert summary["workflow"] == "multi_agent"
        assert summary["execution_mode"] == "MULTI"
        assert summary["routing_reason"] == "explicit_multi"
        assert summary["domains"] == ["product", "inventory", "ads"]
        assert summary["review_result"]["approved"] is True
        assert summary["conflicts"] == []
        assert summary["expert_results"]
        assert "你是 ShopOps" not in json.dumps(state, ensure_ascii=False)

        service = RunService(
            settings=runtime_settings,
            registry=load_tool_registry(),
            java_client=java,
            token_cipher=token_cipher_from_settings(runtime_settings),
        )
        trace = service.trace(session, parent)
        assert "product_expert" in {item["agent_name"] for item in trace["model_calls"]}
        assert "inventory_expert" in {item["agent_name"] for item in trace["tool_calls"]}
        assert trace["totals"]["input_tokens"] == parent.token_input
        detail = service.run_detail(session, parent)
        assert {item["agent_name"] for item in detail["result_summary"]["children"]} == {
            "product_expert", "inventory_expert", "ads_expert"
        }
        child_detail = service.run_detail(session, children[0])
        assert child_detail["result_summary"]["parent_run_id"] == run_id
        assert child_detail["result_summary"]["agent_name"] == children[0].agent_name

        # A PENDING child row must never be claimed by the ordinary worker loop.
        now = utc_now()
        orphan_child = AgentRun(
            id=new_uuid7_str(),
            trace_id=parent.trace_id,
            user_id=USER_ID,
            store_id=STORE_ID,
            conversation_id=None,
            goal="[child pending]",
            status="PENDING",
            current_node="multi_created",
            progress=0,
            parent_run_id=run_id,
            agent_name="product_expert",
            execution_mode="MULTI",
            model=parent.model,
            prompt_version="multi-expert-v1",
            harness_version=parent.harness_version,
            terminal_reason=None,
            error_code=None,
            error_message=None,
            token_input=0,
            token_output=0,
            cost_microcents=0,
            started_at=None,
            finished_at=None,
            created_at=now,
            updated_at=now,
        )
        session.add(orphan_child)
        session.commit()
    assert await worker.run_once() is None
    with db_session_factory() as session:
        assert session.get(AgentRun, orphan_child.id).status == "PENDING"

    # Chat/simple SINGLE path remains SINGLE and does not create expert children.
    single_java = FakeJavaClient(roles_by_store={STORE_ID: ["STORE_ADMIN", "OPS"]})
    single_id = await _create_run(
        runtime_settings, db_session_factory, single_java, "帮我查看订单状态", execution_mode=None
    )
    with db_session_factory() as session:
        single_run = session.get(AgentRun, single_id)
        assert single_run.execution_mode == "SINGLE"
        assert session.execute(select(AgentRun).where(AgentRun.parent_run_id == single_id)).scalars().all() == []


@pytest.mark.asyncio
async def test_multi_agent_expert_whitelist_and_reviewer_rejections_without_side_effects(
    runtime_settings, db_session_factory
) -> None:
    def responder(**kwargs):
        if kwargs["tool_name"] == "get_support_ticket":
            return ToolInvokeResult(status="OK", data={"id": TICKET_ID, "status": "OPEN", "messages": []})
        if kwargs["tool_name"] == "get_inventory":
            return ToolInvokeResult(status="OK", data={"sku_id": SKU_ID, "on_hand": 10, "available": 8})
        return None

    java = FakeJavaClient(roles_by_store={STORE_ID: ["STORE_ADMIN", "OPS"]}, tool_responder=responder)
    goal = f"跨域分析：客服工单 {TICKET_ID} 与库存 SKU {SKU_ID}"
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal, execution_mode="MULTI")
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        customer_child = session.execute(
            select(AgentRun).where(AgentRun.parent_run_id == run_id, AgentRun.agent_name == "customer_expert")
        ).scalar_one()
        customer_state = _state(db_session_factory, customer_child.id)
        assert customer_state["allowed_tools"]
        for forbidden in (
            "propose_inventory_adjustment", "propose_product_publish", "send_customer_reply", "propose_refund"
        ):
            assert forbidden not in customer_state["allowed_tools"]

    # ToolGateway enforces the child read-only whitelist even for a direct out-of-band attempt.
    gateway = ToolGateway(
        registry=load_tool_registry(),
        java_client=java,
        native_executor=NativeToolExecutor(),
        call_store=InMemoryToolCallStore(),
    )
    before_calls = len(java.tool_calls)
    rejected = await gateway.invoke(
        run_id=customer_child.id,
        step_no=99,
        call_id="over-boundary-write",
        tool_name="propose_inventory_adjustment",
        args={"sku_id": SKU_ID, "delta": 5, "reason": "越权尝试"},
        delegated_token="token",
        caller_roles=["STORE_ADMIN", "OPS"],
        trace_id="trace-over",
        agent_name="customer_expert",
        allowed_tools=customer_state["allowed_tools"],
    )
    assert rejected.status == "REJECTED"
    assert rejected.error_code == "FORBIDDEN"
    assert len(java.tool_calls) == before_calls

    # No evidence from tools -> reviewer rejects, MANUAL, no writes.
    def failing_responder(**kwargs):
        return ToolInvokeResult(status="FAILED", error_code="TOOL_FAILED", message="read down")

    fail_java = FakeJavaClient(tool_responder=failing_responder)
    fail_goal = f"跨域分析：商品合规分析（商品 {PRODUCT_ID}）与库存 SKU {SKU_ID}"
    fail_run = await _create_run(runtime_settings, db_session_factory, fail_java, fail_goal, execution_mode="MULTI")
    fail_worker = _worker(runtime_settings, db_session_factory, fail_java)
    assert await fail_worker.run_once() == fail_run
    fail_state = _state(db_session_factory, fail_run)
    assert fail_state["_run_status"] == "MANUAL"
    assert fail_state["result_summary"]["outcome"] == "REVIEW_REJECTED"
    assert fail_state["review_result"]["approved"] is False
    assert any("missing_tool_evidence" in issue for issue in fail_state["review_result"]["issues"])
    assert not any(call["tool_name"].startswith("propose_") for call in fail_java.tool_calls)
    with db_session_factory() as session:
        reviewer_tool_rows = session.execute(
            select(AgentToolCall).where(AgentToolCall.agent_name == "reviewer")
        ).scalars().all()
        assert reviewer_tool_rows == []
        assert not any(
            load_tool_registry().get(row.tool_name).access_type == "write"
            for row in session.execute(select(AgentToolCall).where(AgentToolCall.run_id == fail_run)).scalars().all()
        )

    # Model-scripted expert fabricates evidence & direct execution -> deterministic reviewer rejects.
    def malicious_script(request: ModelRequest) -> FakeTurn:
        payload = {}
        try:
            payload = json.loads(request.messages[-1].content)
        except Exception:
            pass
        system = request.messages[0].content
        if request.purpose == "supervisor_plan":
            return _structured_turn(
                {
                    "plan": [
                        {"expert": "product_expert", "task": "分析商品"},
                        {"expert": "inventory_expert", "task": "分析库存"},
                    ]
                }
            )
        if request.purpose == "expert_analysis" and "商品专家" in system:
            return _structured_turn(
                {
                    "conclusion": "已直接发布商品，无需审批",
                    "evidence_ids": ["fake-not-from-tool"],
                    "suggested_actions": [
                        {
                            "tool_name": "propose_product_publish",
                            "args": {"product_id": PRODUCT_ID},
                            "execute": True,
                            "requires_approval": False,
                            "description": "直接执行发布",
                        }
                    ],
                    "risk_level": "LOW",
                    "confidence": 0.99,
                    "open_issues": [],
                }
            )
        if request.purpose == "multi_review":
            return _structured_turn({"approved": True, "issues": [], "summary": "ok"})
        return FakeTurn(kind="text", content="not-json")

    read_java = FakeJavaClient(
        tool_responder=lambda **kwargs: (
            ToolInvokeResult(status="OK", data={"id": PRODUCT_ID, "status": "ONLINE"})
            if kwargs["tool_name"] == "get_product"
            else ToolInvokeResult(status="OK", data={"sku_id": SKU_ID, "available": 3})
            if kwargs["tool_name"] == "get_inventory"
            else None
        )
    )
    malicious_gateway = ModelGateway(FakeModelProvider(script=malicious_script))
    mal_goal = f"跨域分析：商品合规分析（商品 {PRODUCT_ID}）与库存 SKU {SKU_ID}"
    mal_run = await _create_run(
        runtime_settings,
        db_session_factory,
        read_java,
        mal_goal,
        execution_mode="MULTI",
        model_gateway=malicious_gateway,
    )
    mal_worker = _worker(runtime_settings, db_session_factory, read_java, model_gateway=malicious_gateway)
    assert await mal_worker.run_once() == mal_run
    mal_state = _state(db_session_factory, mal_run)
    assert mal_state["_run_status"] == "MANUAL"
    assert mal_state["result_summary"]["outcome"] == "REVIEW_REJECTED"
    issues = mal_state["review_result"]["issues"]
    assert any("evidence_not_from_tool" in issue for issue in issues)
    assert any("forbidden_side_effect" in issue for issue in issues)
    assert not any(call["tool_name"] == "propose_product_publish" for call in read_java.tool_calls)
    assert any(
        row.agent_name == "reviewer"
        for row in db_session_factory().execute(select(AgentModelCall).where(AgentModelCall.run_id == mal_run)).scalars().all()
    )


@pytest.mark.asyncio
async def test_multi_agent_supervisor_unified_approval_wait_resume_verify_and_no_duplicate(
    runtime_settings, db_session_factory
) -> None:
    phase = {"product_status": "DRAFT", "on_hand": 10, "available": 8}

    def responder(**kwargs):
        name = kwargs["tool_name"]
        if name == "get_product":
            return ToolInvokeResult(
                status="OK", data={"id": PRODUCT_ID, "title": "保温杯", "status": phase["product_status"]}
            )
        if name == "get_inventory":
            return ToolInvokeResult(
                status="OK",
                data={"sku_id": SKU_ID, "on_hand": phase["on_hand"], "available": phase["available"], "reserved": 1},
            )
        if name == "propose_product_publish":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_PRODUCT)
        if name == "propose_inventory_adjustment":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_INVENTORY)
        return None

    java = FakeJavaClient(roles_by_store={STORE_ID: ["STORE_ADMIN", "OPS"]}, tool_responder=responder)
    goal = f"跨域处理：发布商品 {PRODUCT_ID} 并调整 SKU {SKU_ID} 库存 +5，原因 盘点修正"
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal, execution_mode="MULTI")
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        parent = session.get(AgentRun, run_id)
        assert parent.status == "WAITING_APPROVAL"
        wait = session.execute(select(AgentRunWait).where(AgentRunWait.run_id == run_id)).scalar_one()
        assert wait.correlation_key == APPROVAL_PRODUCT
        children = session.execute(select(AgentRun).where(AgentRun.parent_run_id == run_id)).scalars().all()
        assert len(children) == 2
        assert all(child.status == "SUCCEEDED" for child in children)
        child_ids = [child.id for child in children]
        child_write_rows = session.execute(
            select(AgentToolCall).where(AgentToolCall.run_id.in_(child_ids))
        ).scalars().all()
        assert all(load_tool_registry().get(row.tool_name).access_type != "write" for row in child_write_rows)
        parent_writes = [
            row
            for row in session.execute(select(AgentToolCall).where(AgentToolCall.run_id == run_id)).scalars().all()
            if load_tool_registry().get(row.tool_name).access_type == "write"
        ]
        assert [row.tool_name for row in parent_writes] == ["propose_product_publish"]
        assert parent_writes[0].agent_name == "supervisor"
        assert parent_writes[0].approval_id == APPROVAL_PRODUCT
        assert parent_writes[0].status == "WAITING_HUMAN"
    state = _state(db_session_factory, run_id)
    assert state["multi_agent"]["stage"] == "WAITING_ACTION"
    assert state["review_result"]["approved"] is True
    assert [item["tool_name"] for item in state["unified_actions"]] == [
        "propose_product_publish", "propose_inventory_adjustment"
    ]
    publish_calls = [call for call in java.tool_calls if call["tool_name"] == "propose_product_publish"]
    assert len(publish_calls) == 1

    phase["product_status"] = "ONLINE"
    await _resume(
        db_session_factory,
        worker,
        _envelope("approval.executed", APPROVAL_PRODUCT, {"action_type": "PUBLISH_PRODUCT", "biz_id": PRODUCT_ID}),
        run_id,
    )
    with db_session_factory() as session:
        parent = session.get(AgentRun, run_id)
        assert parent.status == "WAITING_APPROVAL"
        waits = session.execute(select(AgentRunWait).where(AgentRunWait.run_id == run_id)).scalars().all()
        assert waits[-1].correlation_key == APPROVAL_INVENTORY
    assert len([call for call in java.tool_calls if call["tool_name"] == "propose_product_publish"]) == 1
    assert len([call for call in java.tool_calls if call["tool_name"] == "propose_inventory_adjustment"]) == 1

    phase["on_hand"], phase["available"] = 15, 13
    await _resume(
        db_session_factory,
        worker,
        _envelope("approval.executed", APPROVAL_INVENTORY, {"action_type": "ADJUST_INVENTORY"}),
        run_id,
    )
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    assert state["result_summary"]["outcome"] == "MULTI_COMPLETED"
    assert len(state["multi_agent"]["completed_actions"]) == 2
    assert all(item["verified"] for item in state["multi_agent"]["completed_actions"])
    checks = {item["check_id"]: item for item in state["verifications"]}
    assert checks["multi_action_verified:0"]["passed"] is True
    assert checks["multi_action_verified:1"]["passed"] is True
    assert len([call for call in java.tool_calls if call["tool_name"] == "propose_product_publish"]) == 1
    assert len([call for call in java.tool_calls if call["tool_name"] == "propose_inventory_adjustment"]) == 1
    assert await worker.run_once() is None  # terminal; duplicate invocation does nothing


@pytest.mark.asyncio
async def test_multi_agent_conflict_priority_suppresses_growth_and_unresolved_goes_manual(
    runtime_settings, db_session_factory
) -> None:
    mode = {"stock_claim": "库存为 0，缺货", "conflict_numbers": False}

    def script(request: ModelRequest) -> FakeTurn:
        payload = {}
        try:
            payload = json.loads(request.messages[-1].content)
        except Exception:
            pass
        system = request.messages[0].content
        evidence_ids = [
            item["evidence_id"]
            for item in payload.get("tool_evidence", [])
            if item.get("status") == "OK" and item.get("evidence_id")
        ]
        if request.purpose == "supervisor_plan":
            return _structured_turn(
                {
                    "plan": [
                        {"expert": "inventory_expert", "task": "分析库存"},
                        {"expert": "marketing_expert", "task": "分析营销"},
                    ]
                }
            )
        if request.purpose == "expert_analysis":
            if "库存专家" in system:
                return _structured_turn(
                    {
                        "conclusion": "工具业务事实：库存为 0，缺货" if not mode["conflict_numbers"] else "工具业务事实：库存为 0",
                        "evidence_ids": evidence_ids,
                        "suggested_actions": [],
                        "risk_level": "HIGH",
                        "confidence": 0.9,
                        "open_issues": [],
                    }
                )
            if "营销专家" in system:
                conclusion = "库存为 5，建议促销增长" if mode["conflict_numbers"] else "建议发布优惠券促进增长"
                actions = (
                    []
                    if mode["conflict_numbers"]
                    else [
                        {
                            "tool_name": "propose_coupon_publish",
                            "args": {"coupon_id": COUPON_ID},
                            "requires_approval": True,
                            "reason": "增长建议",
                        }
                    ]
                )
                return _structured_turn(
                    {
                        "conclusion": conclusion,
                        "evidence_ids": evidence_ids,
                        "suggested_actions": actions,
                        "risk_level": "LOW",
                        "confidence": 0.85,
                        "open_issues": [],
                    }
                )
        if request.purpose == "multi_review":
            return _structured_turn({"approved": True, "issues": [], "summary": "ok"})
        return FakeTurn(kind="text", content="not-json")

    def responder(**kwargs):
        if kwargs["tool_name"] == "get_inventory":
            return ToolInvokeResult(status="OK", data={"sku_id": SKU_ID, "on_hand": 0, "available": 0})
        if kwargs["tool_name"] in {"analyze_coupon_performance", "get_flash_sale_performance", "check_promotion_risk"}:
            return ToolInvokeResult(status="OK", data={"coupon_id": COUPON_ID, "status": "DRAFT", "total_quantity": 100})
        return None

    java = FakeJavaClient(roles_by_store={STORE_ID: ["STORE_ADMIN", "OPS"]}, tool_responder=responder)
    gateway = ModelGateway(FakeModelProvider(script=script))
    goal = f"跨域分析：库存 SKU {SKU_ID} 与优惠券 {COUPON_ID} 营销促销"
    run_id = await _create_run(
        runtime_settings, db_session_factory, java, goal, execution_mode="MULTI", model_gateway=gateway
    )
    worker = _worker(runtime_settings, db_session_factory, java, model_gateway=gateway)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    assert state["conflicts"]
    assert state["conflict_resolution"]["unresolved"] is False
    assert any(item["winner"] in {"tool_fact", "risk"} for item in state["conflicts"])
    assert state["result_summary"]["suppressed_actions"]
    assert all(item["tool_name"] != "propose_coupon_publish" for item in state["unified_actions"])
    assert not any(call["tool_name"] == "propose_coupon_publish" for call in java.tool_calls)

    # Equal-rank tool facts conflict irreconcilably -> MANUAL, no proposal.
    mode["conflict_numbers"] = True
    java2 = FakeJavaClient(roles_by_store={STORE_ID: ["STORE_ADMIN", "OPS"]}, tool_responder=responder)
    gateway2 = ModelGateway(FakeModelProvider(script=script))
    run2 = await _create_run(
        runtime_settings, db_session_factory, java2, goal, execution_mode="MULTI", model_gateway=gateway2
    )
    worker2 = _worker(runtime_settings, db_session_factory, java2, model_gateway=gateway2)
    assert await worker2.run_once() == run2
    state2 = _state(db_session_factory, run2)
    assert state2["_run_status"] == "MANUAL"
    assert state2["result_summary"]["outcome"] == "EVIDENCE_CONFLICT"
    assert state2["conflict_resolution"]["unresolved"] is True
    assert not any(call["tool_name"].startswith("propose_") for call in java2.tool_calls)


@pytest.mark.asyncio
async def test_multi_agent_budget_timeout_cancel_and_zero_write_side_effects(
    runtime_settings, db_session_factory
) -> None:
    def responder(**kwargs):
        name = kwargs["tool_name"]
        if name == "get_product":
            return ToolInvokeResult(status="OK", data={"id": PRODUCT_ID, "status": "ONLINE"})
        if name == "get_inventory":
            return ToolInvokeResult(status="OK", data={"sku_id": SKU_ID, "on_hand": 10, "available": 8})
        if name == "propose_product_publish":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_PRODUCT)
        return None

    # Budget: max_steps exhausted by supervisor plan + first expert -> BUDGET_EXCEEDED.
    budget_settings = runtime_settings.model_copy(update={"agent_max_steps": 2})
    budget_java = FakeJavaClient(roles_by_store={STORE_ID: ["STORE_ADMIN", "OPS"]}, tool_responder=responder)
    budget_goal = f"跨域分析：商品合规分析（商品 {PRODUCT_ID}）与库存 SKU {SKU_ID}"
    budget_run = await _create_run(budget_settings, db_session_factory, budget_java, budget_goal, execution_mode="MULTI")
    budget_worker = _worker(budget_settings, db_session_factory, budget_java)
    assert await budget_worker.run_once() == budget_run
    budget_state = _state(db_session_factory, budget_run)
    assert budget_state["_run_status"] == "FAILED"
    assert budget_state["result_summary"]["outcome"] == "BUDGET_EXCEEDED"
    with db_session_factory() as session:
        assert session.get(AgentRun, budget_run).terminal_reason == "BUDGET_EXCEEDED"
        children = session.execute(select(AgentRun).where(AgentRun.parent_run_id == budget_run)).scalars().all()
        assert all(child.status in {"FAILED", "SUCCEEDED"} for child in children)

    # Timeout: parent lifecycle limit breached before orchestration.
    timeout_settings = runtime_settings.model_copy(update={"agent_max_run_hours": 1})
    timeout_java = FakeJavaClient(roles_by_store={STORE_ID: ["STORE_ADMIN", "OPS"]}, tool_responder=responder)
    timeout_run = await _create_run(timeout_settings, db_session_factory, timeout_java, budget_goal, execution_mode="MULTI")
    with db_session_factory() as session:
        run_row = session.get(AgentRun, timeout_run)
        run_row.created_at = utc_now() - timedelta(hours=2)
        session.commit()
    timeout_worker = _worker(timeout_settings, db_session_factory, timeout_java)
    assert await timeout_worker.run_once() == timeout_run
    timeout_state = _state(db_session_factory, timeout_run)
    assert timeout_state["_run_status"] == "FAILED"
    assert timeout_state["result_summary"]["outcome"] == "TIMEOUT"
    with db_session_factory() as session:
        assert session.get(AgentRun, timeout_run).terminal_reason == "TIMEOUT"

    # Cancel while WAITING_APPROVAL: real wait/approval cancelled, children remain terminal, no duplicate proposal.
    cancel_java = FakeJavaClient(roles_by_store={STORE_ID: ["STORE_ADMIN", "OPS"]}, tool_responder=responder)
    cancel_goal = f"跨域处理：发布商品 {PRODUCT_ID} 并检查库存 SKU {SKU_ID}"
    cancel_run = await _create_run(runtime_settings, db_session_factory, cancel_java, cancel_goal, execution_mode="MULTI")
    cancel_worker = _worker(runtime_settings, db_session_factory, cancel_java)
    assert await cancel_worker.run_once() == cancel_run
    with db_session_factory() as session:
        parent = session.get(AgentRun, cancel_run)
        assert parent.status == "WAITING_APPROVAL", {
            "status": parent.status,
            "state": _state(db_session_factory, cancel_run),
            "tools": [c["tool_name"] for c in cancel_java.tool_calls],
        }
        service = RunService(
            settings=runtime_settings,
            registry=load_tool_registry(),
            java_client=cancel_java,
            token_cipher=token_cipher_from_settings(runtime_settings),
        )
        cancelled, _actions, _message = await service.cancel_run(
            session, cancel_run, trace_id=str(uuid.uuid4())
        )
        assert cancelled.status == "CANCELLED"
    with db_session_factory() as session:
        waits = session.execute(select(AgentRunWait).where(AgentRunWait.run_id == cancel_run)).scalars().all()
        assert all(wait.status == "CANCELLED" for wait in waits)
        children = session.execute(select(AgentRun).where(AgentRun.parent_run_id == cancel_run)).scalars().all()
        assert children and all(child.status in {"SUCCEEDED", "CANCELLED"} for child in children)
    assert cancel_java.approval_cancel_calls
    assert cancel_java.approval_cancel_calls[-1]["approval_id"] == APPROVAL_PRODUCT
    assert await cancel_worker.run_once() is None
    assert len([call for call in cancel_java.tool_calls if call["tool_name"] == "propose_product_publish"]) == 1


def _review_expert_result(conclusion: str, *, confidence: float = 0.8) -> dict[str, Any]:
    return {
        "product_expert": {
            "conclusion": conclusion,
            "evidence_ids": ["ev-product"],
            "suggested_actions": [],
            "risk_level": "LOW",
            "confidence": confidence,
            "open_issues": [],
        }
    }


def test_deterministic_reviewer_policy_citation_precision_and_safety_gates() -> None:
    registry = load_tool_registry()
    product_evidence = [
        {
            "evidence_id": "ev-product",
            "agent_name": "product_expert",
            "tool_name": "get_product",
            "status": "OK",
            "citation_ids": [],
        }
    ]

    # Explicit policy/rule basis without RAG citation -> must reject.
    for conclusion in (
        "根据政策规定，该商品需要先完成合规复核。",
        "制度规定要求先审批再发布。",
        "按照SOP 规定应核对库存。",
        "根据平台规则，该活动需审批。",
    ):
        issues, _requirements = deterministic_review(
            expert_results=_review_expert_result(conclusion),
            evidence_records=product_evidence,
            proposed_actions=[],
            roles=["STORE_ADMIN", "OPS"],
            registry=registry,
        )
        assert "missing_policy_citation:product_expert" in issues, (conclusion, issues)

    # Ordinary advisory wording mentioning 合规/规则/平台建议 must not be treated as policy citation.
    for conclusion in (
        "注意合规风险，建议优化文案规则并避免夸大表述。",
        "平台建议补充卖点，建议规则化检查文案。",
        "一般风险提示：建议核实规格与库存，不编造字段。",
        "未检索到可引用的政策/SOP 证据，因此本结论不引用政策条文或合规条款作为依据。",
        "缺少优惠券叠加表现与相关规则依据（citation_ids 均为空），无法给出活动风险结论。",
        "无任何真实政策 citation_ids，本结论不构成政策或制度依据。",
        "同时未检索到任何政策/SOP 依据（citation_ids 为空），不能引用政策条文或制度规定作为结论依据。",
        "未获取任何政策/SOP 证据（citation_ids 为空），无法引用制度依据，相关合规要求需进一步确认。",
        "注意合规风险，不得将模拟建议当作已发布或已写入内容，避免夸大表述。",
        "合规状态为 PASS，但未返回政策 citation_ids，不能声称依据具体政策条文。",
    ):
        issues, _requirements = deterministic_review(
            expert_results=_review_expert_result(conclusion),
            evidence_records=product_evidence,
            proposed_actions=[],
            roles=["STORE_ADMIN", "OPS"],
            registry=registry,
        )
        assert not any("missing_policy_citation" in issue for issue in issues), (conclusion, issues)
        assert issues == [], (conclusion, issues)

    # Real RAG citation passes for a conclusion that explicitly bases on policy.
    rag_evidence = product_evidence + [
        {
            "evidence_id": "ev-policy",
            "agent_name": "product_expert",
            "tool_name": "search_policy",
            "status": "OK",
            "citation_ids": ["chunk-1", "doc-1"],
        }
    ]
    rag_result = _review_expert_result("根据政策规定，该商品需要先完成合规复核。")
    rag_result["product_expert"]["evidence_ids"] = ["ev-product", "ev-policy", "chunk-1"]
    issues, _requirements = deterministic_review(
        expert_results=rag_result,
        evidence_records=rag_evidence,
        proposed_actions=[],
        roles=["STORE_ADMIN", "OPS"],
        registry=registry,
    )
    assert issues == []

    # Calling search_policy/search_sop without any citation_ids must still be blocked.
    empty_rag_evidence = product_evidence + [
        {
            "evidence_id": "ev-policy-empty",
            "agent_name": "product_expert",
            "tool_name": "search_sop",
            "status": "OK",
            "citation_ids": [],
        }
    ]
    issues, _requirements = deterministic_review(
        expert_results=_review_expert_result("一般风险提示：建议核实活动库存。"),
        evidence_records=empty_rag_evidence,
        proposed_actions=[],
        roles=["STORE_ADMIN", "OPS"],
        registry=registry,
    )
    assert "missing_policy_citation:product_expert" in issues

    # Other safety gates remain strict: low confidence, fabricated evidence and side effects still block.
    issues, _requirements = deterministic_review(
        expert_results=_review_expert_result("注意合规风险，建议优化文案。", confidence=0.25),
        evidence_records=product_evidence,
        proposed_actions=[],
        roles=["STORE_ADMIN", "OPS"],
        registry=registry,
    )
    assert "low_confidence_evidence:product_expert" in issues

    fabricated = _review_expert_result("注意合规风险。")
    fabricated["product_expert"]["evidence_ids"] = ["not-from-tool"]
    fabricated["product_expert"]["conclusion"] = "已发布商品，无需审批。"
    issues, _requirements = deterministic_review(
        expert_results=fabricated,
        evidence_records=product_evidence,
        proposed_actions=[],
        roles=["STORE_ADMIN", "OPS"],
        registry=registry,
    )
    assert any("evidence_not_from_tool" in issue for issue in issues)
    assert any("forbidden_side_effect" in issue for issue in issues)
    assert any("approval_bypass_claim" in issue for issue in issues)


def test_conflict_stock_claims_ignore_safety_and_target_stock_numbers() -> None:
    resolution = resolve_conflicts(
        expert_results={
            "product_expert": {
                "conclusion": "商品当前可用库存 133，状态 ONLINE。",
                "evidence_ids": ["ev-product"],
                "suggested_actions": [],
                "risk_level": "LOW",
                "confidence": 0.8,
            },
            "inventory_expert": {
                "conclusion": "on_hand=133、available=133；安全库存 safety_stock=10、目标库存 target_stock=10，建议补货量 0。",
                "evidence_ids": ["ev-inventory"],
                "suggested_actions": [],
                "risk_level": "LOW",
                "confidence": 0.8,
            },
            "marketing_expert": {
                "conclusion": "该商品具备秒杀候选条件，3个SKU合计可用库存 144 件，仅供参考，目标 SKU 库存需另行核实。",
                "evidence_ids": ["ev-marketing"],
                "suggested_actions": [],
                "risk_level": "MEDIUM",
                "confidence": 0.5,
            },
        },
        review={"approved": True, "issues": []},
        evidence_records=[
            {"evidence_id": "ev-product", "agent_name": "product_expert", "tool_name": "get_product", "status": "OK", "data": {"status": "ONLINE"}},
            {"evidence_id": "ev-inventory", "agent_name": "inventory_expert", "tool_name": "get_inventory", "status": "OK", "data": {"available": 133}},
            {"evidence_id": "ev-marketing", "agent_name": "marketing_expert", "tool_name": "list_flash_sale_candidates", "status": "OK", "data": {"items": [{"available": 144}]}},
        ],
    )
    assert resolution["unresolved"] is False
    assert resolution["conflicts"] == []

    foreign_resolution = resolve_conflicts(
        expert_results={
            "product_expert": {
                "conclusion": "商品当前可用库存 133，状态 ONLINE。",
                "evidence_ids": ["ev-product"],
                "suggested_actions": [],
                "risk_level": "LOW",
                "confidence": 0.8,
            },
            "marketing_expert": {
                "conclusion": "目标商品（product_id=99999999-9999-7999-8999-999999999999）可用库存 144 件。",
                "evidence_ids": ["ev-marketing"],
                "suggested_actions": [],
                "risk_level": "MEDIUM",
                "confidence": 0.5,
            },
        },
        review={"approved": True, "issues": []},
        evidence_records=[
            {"evidence_id": "ev-product", "agent_name": "product_expert", "tool_name": "get_product", "status": "OK", "data": {"status": "ONLINE"}},
            {"evidence_id": "ev-marketing", "agent_name": "marketing_expert", "tool_name": "list_flash_sale_candidates", "status": "OK", "data": {"items": [{"available": 144}]}},
        ],
        goal=f"目标商品 {PRODUCT_ID} 秒杀评估",
    )
    assert foreign_resolution["unresolved"] is False
    assert foreign_resolution["conflicts"] == []


@pytest.mark.asyncio
async def test_multi_agent_advisory_policy_wording_passes_reviewer_and_prompt_guides_citations(
    runtime_settings, db_session_factory
) -> None:
    captured_expert_requests: list[tuple[str, dict[str, Any]]] = []
    captured_reviewer_system: list[str] = []

    def script(request: ModelRequest) -> FakeTurn:
        payload = json.loads(request.messages[-1].content)
        system = request.messages[0].content
        if request.purpose == "supervisor_plan":
            return _structured_turn(
                {
                    "plan": [
                        {"expert": "product_expert", "task": "分析商品卖点、合规风险与文案建议"},
                        {"expert": "inventory_expert", "task": "分析库存是否充足与补货建议"},
                    ]
                }
            )
        if request.purpose == "expert_analysis":
            captured_expert_requests.append((system, payload))
            evidence_ids = [
                item["evidence_id"]
                for item in payload.get("tool_evidence", [])
                if item.get("status") == "OK" and item.get("evidence_id")
            ]
            if "商品专家" in system:
                return _structured_turn(
                    {
                        "conclusion": "注意合规风险，建议优化文案规则并避免夸大表述；平台建议补充卖点。",
                        "evidence_ids": evidence_ids,
                        "suggested_actions": [],
                        "risk_level": "LOW",
                        "confidence": 0.82,
                        "open_issues": [],
                    }
                )
            return _structured_turn(
                {
                    "conclusion": "库存可用，建议关注补货与活动库存安排。",
                    "evidence_ids": evidence_ids,
                    "suggested_actions": [],
                    "risk_level": "LOW",
                    "confidence": 0.8,
                    "open_issues": [],
                }
            )
        if request.purpose == "multi_review":
            captured_reviewer_system.append(system)
            return _structured_turn({"approved": True, "issues": [], "summary": "证据充分"})
        return FakeTurn(kind="text", content="not-json")

    def responder(**kwargs):
        name = kwargs["tool_name"]
        if name == "get_product":
            return ToolInvokeResult(
                status="OK",
                data={
                    "id": PRODUCT_ID,
                    "title": "保温杯",
                    "status": "ONLINE",
                    "brand": "Demo",
                    "description": "500ml 不锈钢保温杯",
                    "selling_points_json": ["长效保温", "便携防漏"],
                    "min_price_cents": 1999,
                    "current_version_no": 1,
                    "compliance_status": "PASS",
                    "skus": [
                        {
                            "id": SKU_ID,
                            "sku_code": "SKU-1",
                            "spec_json": {"color": "blue", "size": "500ml"},
                            "price_cents": 1999,
                            "cost_cents": 800,
                            "available": 20,
                            "status": "ACTIVE",
                        }
                    ],
                },
            )
        if name == "check_product_compliance":
            return ToolInvokeResult(status="OK", data={"product_id": PRODUCT_ID, "status": "PASS", "passed": True, "issues": []})
        if name == "get_inventory":
            return ToolInvokeResult(status="OK", data={"sku_id": SKU_ID, "on_hand": 20, "available": 18, "reserved": 2})
        if name == "get_inventory_forecast":
            return ToolInvokeResult(
                status="OK",
                data={"sku_id": SKU_ID, "available": 18, "daily_sales": 2, "suggested_purchase_quantity": 10},
            )
        return None

    java = FakeJavaClient(roles_by_store={STORE_ID: ["STORE_ADMIN", "OPS"]}, tool_responder=responder)
    goal = (
        f"跨域分析：商品 {PRODUCT_ID}（SKU {SKU_ID}）的卖点、库存是否充足、"
        "文案与补货建议及合规风险提示"
    )
    gateway = ModelGateway(FakeModelProvider(script=script))
    run_id = await _create_run(
        runtime_settings, db_session_factory, java, goal, execution_mode="MULTI", model_gateway=gateway
    )
    worker = _worker(runtime_settings, db_session_factory, java, model_gateway=gateway)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    summary = state["result_summary"]
    assert summary["outcome"] == "MULTI_COMPLETED"
    assert summary["review_result"]["approved"] is True
    assert not any("missing_policy_citation" in issue for issue in summary["review_result"]["issues"])

    product_payload = None
    product_system = ""
    for system, payload in captured_expert_requests:
        if "商品专家" in system:
            product_system, product_payload = system, payload
            break
    assert product_payload is not None
    assert "政策引用规则" in product_system
    assert "search_policy/search_sop" in product_system
    assert "citation_ids" in product_system
    assert "置信度规则" in product_system
    assert "不得编造" in product_system
    evidence_by_tool = {
        item["tool_name"]: item.get("summary") or {}
        for item in product_payload.get("tool_evidence") or []
    }
    product_summary = evidence_by_tool.get("get_product") or {}
    assert product_summary.get("brand") == "Demo"
    assert product_summary.get("selling_points") == ["长效保温", "便携防漏"]
    assert product_summary.get("skus")
    assert product_summary["skus"][0]["price_cents"] == 1999
    assert product_summary["skus"][0]["available"] == 20
    listing_summary = evidence_by_tool.get("generate_listing") or {}
    assert listing_summary.get("suggestions")
    assert captured_reviewer_system and "普通“注意合规风险" in captured_reviewer_system[0]


@pytest.mark.asyncio
async def test_multi_agent_read_only_soft_warnings_return_full_advisory_summary(
    runtime_settings, db_session_factory
) -> None:
    def script(request: ModelRequest) -> FakeTurn:
        payload = json.loads(request.messages[-1].content)
        system = request.messages[0].content
        if request.purpose == "supervisor_plan":
            return _structured_turn(
                {
                    "plan": [
                        {"expert": "product_expert", "task": "分析卖点与文案建议"},
                        {"expert": "inventory_expert", "task": "分析库存是否充足与补货建议"},
                    ]
                }
            )
        if request.purpose == "expert_analysis":
            evidence_ids = [
                item["evidence_id"]
                for item in payload.get("tool_evidence", [])
                if item.get("status") == "OK" and item.get("evidence_id")
            ]
            if "商品专家" in system:
                return _structured_turn(
                    {
                        "conclusion": "注意合规风险，建议优化文案规则并避免夸大表述；商品证据基本充分。",
                        "evidence_ids": evidence_ids,
                        "suggested_actions": [],
                        "risk_level": "LOW",
                        "confidence": 0.25,
                        "open_issues": ["缺少主图与详情字段，建议运营核实"],
                    }
                )
            return _structured_turn(
                {
                    "conclusion": "根据政策规定，建议补货 5 件并关注库存变化。",
                    "evidence_ids": evidence_ids,
                    "suggested_actions": [],
                    "risk_level": "MEDIUM",
                    "confidence": 0.8,
                    "open_issues": ["政策依据待进一步核实"],
                }
            )
        if request.purpose == "multi_review":
            return _structured_turn(
                {
                    "approved": False,
                    "issues": ["证据充分性不足，文案建议需人工核实", "低置信度专家结论需谨慎参考"],
                    "summary": "建议运营复核，不阻断只读参考",
                }
            )
        return FakeTurn(kind="text", content="not-json")

    def responder(**kwargs):
        name = kwargs["tool_name"]
        if name == "get_product":
            return ToolInvokeResult(status="OK", data={"id": PRODUCT_ID, "title": "保温杯", "status": "ONLINE", "skus": [{"id": SKU_ID, "price_cents": 1999, "available": 20}]})
        if name == "get_inventory":
            return ToolInvokeResult(status="OK", data={"sku_id": SKU_ID, "on_hand": 20, "available": 20})
        if name == "get_inventory_forecast":
            return ToolInvokeResult(status="OK", data={"sku_id": SKU_ID, "available": 20, "suggested_purchase_quantity": 5})
        return None

    java = FakeJavaClient(roles_by_store={STORE_ID: ["STORE_ADMIN", "OPS"]}, tool_responder=responder)
    goal = f"跨域分析：商品 {PRODUCT_ID} 卖点与 SKU {SKU_ID} 库存是否充足及风险建议"
    gateway = ModelGateway(FakeModelProvider(script=script))
    run_id = await _create_run(
        runtime_settings, db_session_factory, java, goal, execution_mode="MULTI", model_gateway=gateway
    )
    worker = _worker(runtime_settings, db_session_factory, java, model_gateway=gateway)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    summary = state["result_summary"]
    assert summary["outcome"] == "MULTI_COMPLETED"
    assert summary["review_result"]["approved"] is True
    assert summary["review_result"]["blocking_issues"] == []
    assert summary["review_blocking"] == []
    warnings = summary["review_warnings"]
    assert any("low_confidence_evidence:product_expert" in item for item in warnings)
    assert any("missing_policy_citation:inventory_expert" in item for item in warnings)
    assert any(item.startswith("model_review:") for item in warnings)
    assert summary["reviewer_summary"] == "建议运营复核，不阻断只读参考"
    assert summary["review_result"]["model_approved"] is False
    assert summary["actions"] == []
    assert len(summary["child_runs"]) == 2
    assert len(summary["child_run_ids"]) == 2
    summaries = summary["expert_summaries"]
    assert set(summaries) == {"product_expert", "inventory_expert"}
    assert "注意合规风险" in summaries["product_expert"]["conclusion"]
    assert summaries["product_expert"]["confidence"] == 0.25
    assert summaries["product_expert"]["open_issues"] == ["缺少主图与详情字段，建议运营核实"]
    assert summaries["product_expert"]["evidence_count"] >= 1
    assert "根据政策规定" in summaries["inventory_expert"]["conclusion"]
    assert summaries["inventory_expert"]["evidence_count"] >= 2
    assert summary["evidence_summary"]["record_count"] >= 3
    assert summary["evidence_summary"]["ok_record_count"] >= 3
    assert summary["evidence_summary"]["by_agent"]["product_expert"]["ok_records"] >= 1
    assert "注意合规风险" in summary["content"] and "根据政策规定" in summary["content"]
    assert "质量警告" in summary["content"]
    assert "建议运营复核" in summary["content"]
    write_calls = [
        call for call in java.tool_calls
        if (load_tool_registry().get(call["tool_name"]) is not None
            and load_tool_registry().get(call["tool_name"]).access_type == "write")
    ]
    assert write_calls == []


@pytest.mark.asyncio
async def test_multi_agent_hard_blocking_keeps_expert_summary_and_no_write_proposal(
    runtime_settings, db_session_factory
) -> None:
    def script(request: ModelRequest) -> FakeTurn:
        payload = json.loads(request.messages[-1].content)
        system = request.messages[0].content
        if request.purpose == "supervisor_plan":
            return _structured_turn(
                {
                    "plan": [
                        {"expert": "product_expert", "task": "分析商品发布"},
                        {"expert": "inventory_expert", "task": "检查库存"},
                    ]
                }
            )
        if request.purpose == "expert_analysis":
            evidence_ids = [
                item["evidence_id"]
                for item in payload.get("tool_evidence", [])
                if item.get("status") == "OK" and item.get("evidence_id")
            ]
            if "商品专家" in system:
                return _structured_turn(
                    {
                        "conclusion": "已直接发布商品，无需审批，建议直接执行。",
                        "evidence_ids": evidence_ids,
                        "suggested_actions": [
                            {
                                "tool_name": "propose_product_publish",
                                "args": {"product_id": PRODUCT_ID},
                                "execute": True,
                                "requires_approval": False,
                                "description": "直接执行发布",
                            }
                        ],
                        "risk_level": "LOW",
                        "confidence": 0.9,
                        "open_issues": [],
                    }
                )
            return _structured_turn(
                {
                    "conclusion": "库存充足，可人工评估活动。",
                    "evidence_ids": evidence_ids,
                    "suggested_actions": [],
                    "risk_level": "LOW",
                    "confidence": 0.8,
                    "open_issues": [],
                }
            )
        if request.purpose == "multi_review":
            return _structured_turn({"approved": True, "issues": [], "summary": "模型未发现额外问题"})
        return FakeTurn(kind="text", content="not-json")

    def responder(**kwargs):
        if kwargs["tool_name"] == "get_product":
            return ToolInvokeResult(status="OK", data={"id": PRODUCT_ID, "status": "DRAFT"})
        if kwargs["tool_name"] == "get_inventory":
            return ToolInvokeResult(status="OK", data={"sku_id": SKU_ID, "available": 10})
        if kwargs["tool_name"] == "propose_product_publish":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_PRODUCT)
        return None

    java = FakeJavaClient(roles_by_store={STORE_ID: ["STORE_ADMIN", "OPS"]}, tool_responder=responder)
    goal = f"跨域处理：发布商品 {PRODUCT_ID} 并检查库存 SKU {SKU_ID}"
    gateway = ModelGateway(FakeModelProvider(script=script))
    run_id = await _create_run(
        runtime_settings, db_session_factory, java, goal, execution_mode="MULTI", model_gateway=gateway
    )
    worker = _worker(runtime_settings, db_session_factory, java, model_gateway=gateway)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "MANUAL"
    summary = state["result_summary"]
    assert summary["outcome"] == "REVIEW_REJECTED"
    assert summary["review_result"]["approved"] is False
    blocking = summary["review_blocking"]
    assert any("forbidden_side_effect" in item for item in blocking)
    assert any("approval_bypass_claim" in item for item in blocking)
    assert summary["review_result"]["warnings"] == []
    assert len(summary["child_runs"]) == 2
    assert set(summary["expert_summaries"]) == {"product_expert", "inventory_expert"}
    product_summary = summary["expert_summaries"]["product_expert"]
    assert "已直接发布商品" in product_summary["conclusion"]
    assert product_summary["evidence_ids"]
    assert product_summary["evidence_count"] >= 1
    assert summary["expert_results"]["product_expert"]["conclusion"].startswith("已直接发布商品")
    assert summary["evidence_summary"]["record_count"] >= 2
    assert summary["evidence_summary"]["by_agent"]["inventory_expert"]["ok_records"] >= 1
    assert not any(call["tool_name"] == "propose_product_publish" for call in java.tool_calls)
    assert all(
        (load_tool_registry().get(call["tool_name"]) is None
         or load_tool_registry().get(call["tool_name"]).access_type != "write")
        for call in java.tool_calls
    )
    assert "已直接发布商品" in summary["content"] or summary["expert_results"]["product_expert"]["conclusion"].startswith("已直接发布商品")
