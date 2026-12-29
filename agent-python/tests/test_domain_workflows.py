from __future__ import annotations

import json
import uuid
from typing import Any

import pytest
from sqlalchemy import select

from app.core.auth import AuthenticatedUser
from app.core.ids import new_uuid7_str
from app.model_gateway.contracts import FakeTurn, ModelRequest
from app.model_gateway.fake import FakeModelProvider
from app.model_gateway.gateway import ModelGateway
from app.models.entities import AgentCheckpoint, AgentModelCall, AgentRun, AgentRunWait
from app.rag.embeddings import FakeEmbedder
from app.runtime.credentials import token_cipher_from_settings
from app.runtime.events import RuntimeEventConsumer
from app.runtime.run_service import RunService
from app.runtime.worker import RuntimeWorker
from app.schemas.runtime import RunCreateRequest
from app.tools.contracts import ToolInvokeResult
from app.tools.registry import load_tool_registry
from tests.runtime_helpers import FakeJavaClient

STORE_ID = "aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa"
USER_ID = "bbbbbbbb-bbbb-7bbb-8bbb-bbbbbbbbbbbb"
PRODUCT_ID = "44444444-4444-7444-8444-444444444444"
CATEGORY_ID = "4f4f4f4f-4444-7444-8444-4f4f4f4f4f4f"
SKU_ID = "55555555-5555-7555-8555-555555555555"
ORDER_ID = "22222222-2222-7222-8222-222222222222"
ITEM_ID = "33333333-3333-7333-8333-333333333333"
CAMPAIGN_ID = "66666666-6666-7666-8666-666666666666"
BATCH_ID = "77777777-7777-7777-8777-777777777777"
ANOMALY_ID = "88888888-8888-7888-8888-888888888888"
ACTIVITY_ID = "99999999-9999-7999-8999-999999999999"
ACTIVITY_ITEM_ID = "aaaaaaaa-1111-7111-8111-aaaaaaaaaaaa"
COUPON_ID = "bbbbbbbb-1111-7111-8111-bbbbbbbbbbbb"
APPROVAL_PRODUCT = "cccccccc-1111-7111-8111-cccccccccccc"
APPROVAL_PURCHASE = "dddddddd-1111-7111-8111-dddddddddddd"
APPROVAL_ADJUST = "eeeeeeee-1111-7111-8111-eeeeeeeeeeee"
APPROVAL_AD_PAUSE = "ffffffff-1111-7111-8111-ffffffffffff"
APPROVAL_AD_IMPORT = "12121212-1111-7111-8111-121212121212"
APPROVAL_RESHIP = "13131313-1111-7111-8111-131313131313"
APPROVAL_CONTACT = "14141414-1111-7111-8111-141414141414"
APPROVAL_COUPON_PUBLISH = "15151515-1111-7111-8111-151515151515"
APPROVAL_COUPON_QTY = "16161616-1111-7111-8111-161616161616"
SOP_DOC_ID = "17171717-1111-7111-8111-171717171717"
SOP_CHUNK_ID = "18181818-1111-7111-8111-181818181818"


class FakeKnowledge:
    def __init__(self, mode: str = "ok") -> None:
        self.mode = mode
        self.embedder = FakeEmbedder(model_name="fake-workflow", dimension=128)
        self.queries: list[dict[str, Any]] = []

    async def search(
        self,
        *,
        query: str,
        store_id: str | None = None,
        doc_type: str | None = None,
        top_k: int | None = None,
    ) -> list[dict[str, Any]]:
        self.queries.append({"query": query, "doc_type": doc_type, "top_k": top_k, "store_id": store_id})
        if self.mode == "no_answer":
            return []
        item = {
            "chunk_id": SOP_CHUNK_ID,
            "document_id": SOP_DOC_ID,
            "document_version": "v1",
            "version": "v1",
            "chunk_no": 1,
            "title": "延迟发货异常处理 SOP",
            "doc_type": doc_type or "SOP",
            "content": "延迟发货先核实仓库与物流，再提交加急或补发审批，禁止未经审批直接承诺。",
            "score": 0.9,
            "rerank_score": 0.9,
            "source": "seed/sop.md",
            "scope_key": "GLOBAL",
        }
        if self.mode == "conflict":
            item["conflict"] = True
        return [item]


def _java(tool_responder=None, *, roles: list[str] | None = None) -> FakeJavaClient:
    return FakeJavaClient(
        roles_by_store={STORE_ID: roles or ["STORE_ADMIN", "OPS"]},
        tool_responder=tool_responder,
    )


async def _create_run(runtime_settings, session_factory, java: FakeJavaClient, goal: str) -> str:
    with session_factory() as session:
        service = RunService(
            settings=runtime_settings,
            registry=load_tool_registry(),
            java_client=java,
            token_cipher=token_cipher_from_settings(runtime_settings),
        )
        run, _ = await service.create_run(
            session,
            user=AuthenticatedUser(user_id=USER_ID, platform_role=None, claims={}),
            user_jwt="user-jwt",
            trace_id=new_uuid7_str(),
            idempotency_key=f"idem-{uuid.uuid4()}",
            request=RunCreateRequest(store_id=uuid.UUID(STORE_ID), goal=goal),
        )
        return run.id


def _worker(
    runtime_settings,
    session_factory,
    java: FakeJavaClient,
    *,
    knowledge: FakeKnowledge | None = None,
    script: list[FakeTurn] | None = None,
) -> RuntimeWorker:
    return RuntimeWorker(
        settings=runtime_settings,
        session_factory=session_factory,
        registry=load_tool_registry(),
        java_client=java,
        model_gateway=ModelGateway(FakeModelProvider(script=script or [])),
        knowledge_service=knowledge or FakeKnowledge(),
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
    base = {"approval_id": approval_id}
    if payload:
        base.update(payload)
    return {
        "event_id": str(uuid.uuid4()),
        "event_type": event_type,
        "occurred_at": "2026-12-28T10:00:00Z",
        "trace_id": str(uuid.uuid4()),
        "store_id": STORE_ID,
        "aggregate_type": "APPROVAL",
        "aggregate_id": approval_id,
        "aggregate_version": 1,
        "payload": base,
    }


async def _resume(session_factory, worker: RuntimeWorker, envelope: dict[str, Any], run_id: str) -> None:
    consumer = RuntimeEventConsumer(session_factory=session_factory)
    assert consumer.handle_envelope(envelope) is True
    assert await worker.run_once() == run_id


def _tool_names(java: FakeJavaClient) -> list[str]:
    return [call["tool_name"] for call in java.tool_calls]


def _waiting(tool_name: str, approval_id: str, *, extra: dict[str, Any] | None = None):
    def responder(**kwargs):
        if kwargs.get("tool_name") == tool_name:
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=approval_id, message="human required")
        return extra.get(kwargs["tool_name"]) if extra and kwargs["tool_name"] in extra else None

    return responder


# ---------------------------------------------------------------- product
@pytest.mark.asyncio
async def test_product_workflow_listing_read_uses_native_compute_and_model_analysis(
    runtime_settings, db_session_factory
) -> None:
    def responder(**kwargs):
        name = kwargs["tool_name"]
        if name == "get_product":
            return ToolInvokeResult(
                status="OK",
                data={
                    "id": kwargs["args"].get("product_id"),
                    "title": "保温杯 500ml",
                    "status": "ONLINE",
                    "brand": "Demo",
                    "skus": [{"id": SKU_ID, "sku_code": "SKU-1", "price_cents": 8900}],
                },
            )
        if name == "check_product_compliance":
            return ToolInvokeResult(status="OK", data={"status": "PASSED", "passed": True, "issues": []})
        return None

    java = _java(responder)
    goal = f"商品工作流：为商品 {PRODUCT_ID} 生成 listing 文案"
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal)
    script = [FakeTurn(kind="structured", structured_output={"summary": "listing 优化建议", "recommended_actions": [], "risk_notes": [], "needs_human": False})]
    worker = _worker(runtime_settings, db_session_factory, java, script=script)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    assert state["workflow"] == "product_ops"
    assert state["injected_skills"] == ["product_ops"]
    assert state["execution_mode"] == "SINGLE"
    assert state["routing_reason"] == "workflow_route:product_ops"
    assert "generate_listing" in state["allowed_tools"]
    assert state["result_summary"]["outcome"] == "LISTING_SUGGESTION"
    assert state["result_summary"]["model_analysis"]["structured"] is True
    assert state["result_summary"]["model_analysis"]["summary"] == "listing 优化建议"
    assert "未写入商品实体" in state["result_summary"]["content"]
    # generate_listing is native (not Java); no write tool was called.
    names = _tool_names(java)
    assert "get_product" in names and "check_product_compliance" in names
    assert "generate_listing" not in names
    assert not any(name.startswith("propose_") or "create_product" in name for name in names)
    with db_session_factory() as session:
        assert session.execute(select(AgentModelCall).where(AgentModelCall.run_id == run_id)).scalars().all()


@pytest.mark.asyncio
async def test_product_workflow_publish_approval_resume_verifies_online(
    runtime_settings, db_session_factory
) -> None:
    product_state = {"status": "DRAFT"}
    extra = {
        "get_product": ToolInvokeResult(
            status="OK",
            data={"id": PRODUCT_ID, "title": "保温杯", "status": product_state["status"], "current_version_no": 2},
        )
    }

    def responder(**kwargs):
        if kwargs["tool_name"] == "propose_product_publish":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_PRODUCT)
        return None

    java = _java(responder)
    run_id = await _create_run(runtime_settings, db_session_factory, java, f"商品工作流：发布商品 {PRODUCT_ID}")
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        assert run.status == "WAITING_APPROVAL"
        wait = session.execute(select(AgentRunWait).where(AgentRunWait.run_id == run_id)).scalar_one()
        assert wait.correlation_key == APPROVAL_PRODUCT and wait.wait_type == "APPROVAL"
    state = _state(db_session_factory, run_id)
    assert state["product_workflow"]["stage"] == "WAITING_PUBLISH_APPROVAL"
    proposal_calls = [c for c in java.tool_calls if c["tool_name"] == "propose_product_publish"]
    assert len(proposal_calls) == 1
    assert proposal_calls[0]["args"] == {"product_id": PRODUCT_ID}  # version fields not fabricated

    def post_resume_responder(**kwargs):
        if kwargs["tool_name"] == "propose_product_publish":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_PRODUCT)
        return None

    java.tool_responder = post_resume_responder
    java.tool_results["get_product"] = ToolInvokeResult(
        status="OK", data={"id": PRODUCT_ID, "status": "ONLINE", "current_version_no": 3}
    )
    await _resume(
        db_session_factory,
        worker,
        _envelope("approval.executed", APPROVAL_PRODUCT, {"action_type": "PUBLISH_PRODUCT", "biz_id": PRODUCT_ID}),
        run_id,
    )
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    assert state["result_summary"]["outcome"] == "PUBLISH_VERIFIED"
    assert "ONLINE" in state["result_summary"]["content"]
    assert len([c for c in java.tool_calls if c["tool_name"] == "propose_product_publish"]) == 1
    checks = {item["check_id"]: item for item in state["verifications"]}
    assert checks["product_ops_resume_verified"]["passed"] is True


@pytest.mark.asyncio
async def test_product_workflow_publish_rejected_no_false_success_and_approver_boundary(
    runtime_settings, db_session_factory
) -> None:
    def responder(**kwargs):
        if kwargs["tool_name"] == "propose_product_publish":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_PRODUCT)
        return None

    java = _java(responder)
    run_id = await _create_run(runtime_settings, db_session_factory, java, f"商品工作流：发布商品 {PRODUCT_ID}")
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    await _resume(
        db_session_factory,
        worker,
        _envelope("approval.decided", APPROVAL_PRODUCT, {"approval_mode": "APPROVAL", "status": "REJECTED"}),
        run_id,
    )
    state = _state(db_session_factory, run_id)
    assert state["result_summary"]["outcome"] == "PUBLISH_PRODUCT_REJECTED"
    assert "未执行" in state["result_summary"]["content"]
    assert "已发布" not in state["result_summary"]["content"]
    assert len([c for c in java.tool_calls if c["tool_name"] == "propose_product_publish"]) == 1

    # APPROVER gets read-only product_ops tools; publish attempt must not reach Java write.
    approver_java = _java(responder, roles=["APPROVER"])
    approver_run = await _create_run(
        runtime_settings, db_session_factory, approver_java, f"商品工作流：发布商品 {PRODUCT_ID}"
    )
    approver_worker = _worker(runtime_settings, db_session_factory, approver_java)
    assert await approver_worker.run_once() == approver_run
    approver_state = _state(db_session_factory, approver_run)
    assert approver_state["_run_status"] == "MANUAL"
    assert approver_state["result_summary"]["outcome"] == "PERMISSION_DENIED"
    assert "propose_product_publish" not in approver_state["allowed_tools"]
    assert "propose_product_publish" not in _tool_names(approver_java)


# -------------------------------------------------------------- inventory
@pytest.mark.asyncio
async def test_inventory_workflow_trend_read_and_missing_data_explained(
    runtime_settings, db_session_factory
) -> None:
    def responder(**kwargs):
        if kwargs["tool_name"] == "get_sales_trend":
            if kwargs["args"].get("sku_id") == SKU_ID:
                return ToolInvokeResult(
                    status="OK",
                    data={"sku_id": SKU_ID, "days": 7, "total_sales": 42, "points": [{"date": "2026-12-27", "sales": 6}]},
                )
        if kwargs["tool_name"] == "get_inventory_forecast":
            return ToolInvokeResult(status="OK", data={})
        return None

    java = _java(responder)
    run_id = await _create_run(runtime_settings, db_session_factory, java, f"库存工作流：查询 SKU {SKU_ID} 销量趋势")
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    assert state["workflow"] == "inventory_ops"
    assert state["injected_skills"] == ["inventory_ops"]
    assert state["result_summary"]["outcome"] == "SALES_TREND"
    assert "42" in state["result_summary"]["content"]
    assert "get_sales_trend" in _tool_names(java)

    forecast_run = await _create_run(
        runtime_settings, db_session_factory, java, f"库存工作流：预测 SKU {SKU_ID} 库存"
    )
    assert await worker.run_once() == forecast_run
    forecast_state = _state(db_session_factory, forecast_run)
    assert forecast_state["result_summary"]["outcome"] == "INSUFFICIENT_DATA"
    assert "未编造" in forecast_state["result_summary"]["content"]


@pytest.mark.asyncio
async def test_inventory_workflow_purchase_approval_resume_verifies_list(
    runtime_settings, db_session_factory
) -> None:
    def responder(**kwargs):
        if kwargs["tool_name"] == "propose_purchase_order":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_PURCHASE)
        if kwargs["tool_name"] == "list_purchase_orders":
            return ToolInvokeResult(
                status="OK",
                data={
                    "orders": [
                        {
                            "id": str(uuid.uuid4()),
                            "sku_id": SKU_ID,
                            "quantity": 20,
                            "supplier": "测试供应商",
                            "status": "ORDERED",
                            "expected_at": "2026-12-31T00:00:00Z",
                        }
                    ]
                },
            )
        return None

    java = _java(_waiting("propose_purchase_order", APPROVAL_PURCHASE, extra={"list_purchase_orders": ToolInvokeResult(
        status="OK",
        data={"orders": [{"id": str(uuid.uuid4()), "sku_id": SKU_ID, "quantity": 20, "supplier": "测试供应商", "status": "ORDERED"}]},
    )}))
    goal = (
        f"库存工作流：为 SKU {SKU_ID} 提交采购单，数量 20，供应商 测试供应商，预计到货 2026-12-31"
    )
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal)
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "WAITING_APPROVAL"
    assert state["inventory_workflow"]["stage"] == "WAITING_PURCHASE_APPROVAL"
    calls = [c for c in java.tool_calls if c["tool_name"] == "propose_purchase_order"]
    assert len(calls) == 1
    assert calls[0]["args"] == {
        "sku_id": SKU_ID,
        "quantity": 20,
        "supplier": "测试供应商",
        "expected_at": "2026-12-31T00:00:00Z",
    }
    await _resume(
        db_session_factory,
        worker,
        _envelope("approval.executed", APPROVAL_PURCHASE, {"action_type": "CREATE_PURCHASE_ORDER"}),
        run_id,
    )
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    assert state["result_summary"]["outcome"] == "PURCHASE_VERIFIED"
    assert len([c for c in java.tool_calls if c["tool_name"] == "propose_purchase_order"]) == 1
    assert "list_purchase_orders" in _tool_names(java)


@pytest.mark.asyncio
async def test_inventory_workflow_adjustment_resume_verifies_delta_and_timeout_handoff(
    runtime_settings, db_session_factory
) -> None:
    inventory_data = {"sku_id": SKU_ID, "on_hand": 10, "available": 8, "reserved": 1, "locked": 1}

    def responder(**kwargs):
        if kwargs["tool_name"] == "get_inventory":
            return ToolInvokeResult(status="OK", data=dict(inventory_data))
        if kwargs["tool_name"] == "propose_inventory_adjustment":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_ADJUST)
        if kwargs["tool_name"] == "get_sales_trend":
            return ToolInvokeResult(status="FAILED", error_code="TOOL_TIMEOUT", message="timeout")
        return None

    java = _java(responder)
    run_id = await _create_run(
        runtime_settings, db_session_factory, java, f"库存工作流：调整 SKU {SKU_ID} 库存 +5，原因 盘点修正"
    )
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "WAITING_APPROVAL"
    calls = [c for c in java.tool_calls if c["tool_name"] == "propose_inventory_adjustment"]
    assert len(calls) == 1 and calls[0]["args"]["delta"] == 5
    assert calls[0]["args"]["reason"] == "盘点修正"
    inventory_data.update({"on_hand": 15, "available": 13})
    await _resume(
        db_session_factory,
        worker,
        _envelope("approval.executed", APPROVAL_ADJUST, {"action_type": "ADJUST_INVENTORY"}),
        run_id,
    )
    state = _state(db_session_factory, run_id)
    assert state["result_summary"]["outcome"] == "ADJUSTMENT_VERIFIED"
    checks = {item["check_id"]: item for item in state["verifications"]}
    assert checks["inventory_ops_resume_verified"]["passed"] is True
    assert len([c for c in java.tool_calls if c["tool_name"] == "propose_inventory_adjustment"]) == 1

    timeout_run = await _create_run(
        runtime_settings, db_session_factory, java, f"库存工作流：查询 SKU {SKU_ID} 销量趋势"
    )
    assert await worker.run_once() == timeout_run
    timeout_state = _state(db_session_factory, timeout_run)
    assert timeout_state["_run_status"] == "MANUAL"
    assert timeout_state["result_summary"]["outcome"] == "TOOL_TIMEOUT"
    assert "超时" in timeout_state["result_summary"]["content"]


# ------------------------------------------------------------------- ads
@pytest.mark.asyncio
async def test_ads_workflow_performance_cites_metrics_and_time_range(
    runtime_settings, db_session_factory
) -> None:
    def responder(**kwargs):
        if kwargs["tool_name"] == "query_ad_performance":
            return ToolInvokeResult(
                status="OK",
                data={"impressions": 1000, "clicks": 50, "spend_cents": 5000, "revenue_cents": 10000, "roas": 2.0},
            )
        return None

    java = _java(responder)
    goal = f"广告工作流：查询广告表现 2026-12-01 到 2026-12-07，广告活动 {CAMPAIGN_ID}"
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal)
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    assert state["workflow"] == "ads_ops"
    assert state["injected_skills"] == ["ads_ops"]
    summary = state["result_summary"]
    assert summary["outcome"] == "AD_PERFORMANCE"
    assert "2026-12-01T00:00:00Z" in summary["content"] and "2026-12-07T00:00:00Z" in summary["content"]
    assert "2.0" in summary["content"] or "roas：2.0" in summary["content"]
    assert summary["citations"][0]["metrics"]["impressions"] == 1000
    query_call = [c for c in java.tool_calls if c["tool_name"] == "query_ad_performance"][0]
    assert query_call["args"]["campaign_id"] == CAMPAIGN_ID
    assert query_call["args"]["from"] == "2026-12-01T00:00:00Z"
    assert query_call["args"]["to"] == "2026-12-07T00:00:00Z"


@pytest.mark.asyncio
async def test_ads_workflow_pause_approval_resume_and_insufficient_metrics(
    runtime_settings, db_session_factory
) -> None:
    ad_state = {"status": "ACTIVE"}

    def responder(**kwargs):
        if kwargs["tool_name"] == "propose_campaign_pause":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_AD_PAUSE)
        if kwargs["tool_name"] == "explain_ad_anomaly":
            return ToolInvokeResult(status="OK", data={"campaign_id": CAMPAIGN_ID, "status": ad_state["status"]})
        if kwargs["tool_name"] == "query_ad_performance":
            return ToolInvokeResult(status="OK", data={})
        return None

    java = _java(responder)
    run_id = await _create_run(runtime_settings, db_session_factory, java, f"广告工作流：暂停广告活动 {CAMPAIGN_ID}")
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "WAITING_APPROVAL"
    assert state["ads_workflow"]["stage"] == "WAITING_PAUSE_APPROVAL"
    assert len([c for c in java.tool_calls if c["tool_name"] == "propose_campaign_pause"]) == 1
    ad_state["status"] = "PAUSED"
    await _resume(
        db_session_factory,
        worker,
        _envelope("approval.executed", APPROVAL_AD_PAUSE, {"action_type": "PAUSE_AD_CAMPAIGN"}),
        run_id,
    )
    state = _state(db_session_factory, run_id)
    assert state["result_summary"]["outcome"] == "CAMPAIGN_PAUSED"
    assert state["result_summary"]["verification"]["verified"] is True
    assert len([c for c in java.tool_calls if c["tool_name"] == "propose_campaign_pause"]) == 1

    insufficient_run = await _create_run(
        runtime_settings, db_session_factory, java, "广告工作流：查询广告表现 2026-12-01 到 2026-12-07"
    )
    assert await worker.run_once() == insufficient_run
    insufficient_state = _state(db_session_factory, insufficient_run)
    assert insufficient_state["result_summary"]["outcome"] == "INSUFFICIENT_DATA"
    assert "未返回足够指标" in insufficient_state["result_summary"]["content"]


@pytest.mark.asyncio
async def test_ads_workflow_import_confirmation_resume_and_approver_boundary(
    runtime_settings, db_session_factory
) -> None:
    batch_state = {"status": "READY"}

    def responder(**kwargs):
        if kwargs["tool_name"] == "import_ads_csv":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_AD_IMPORT)
        if kwargs["tool_name"] == "get_ad_import_status":
            return ToolInvokeResult(status="OK", data={"batch_id": BATCH_ID, "status": batch_state["status"]})
        if kwargs["tool_name"] == "propose_campaign_pause":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_AD_PAUSE)
        return None

    java = _java(responder)
    goal = f"广告工作流：导入广告 CSV，批次 ID {BATCH_ID}，模式 OVERWRITE"
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal)
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "WAITING_CONFIRMATION"
    call = [c for c in java.tool_calls if c["tool_name"] == "import_ads_csv"][0]
    assert call["args"] == {"batch_id": BATCH_ID, "import_mode": "OVERWRITE"}
    batch_state["status"] = "APPLIED"
    await _resume(
        db_session_factory,
        worker,
        _envelope("approval.executed", APPROVAL_AD_IMPORT, {"action_type": "IMPORT_ADS_CSV"}),
        run_id,
    )
    state = _state(db_session_factory, run_id)
    assert state["result_summary"]["outcome"] == "IMPORT_VERIFIED"
    assert "APPLIED" in state["result_summary"]["content"]

    approver_java = _java(responder, roles=["APPROVER"])
    approver_run = await _create_run(
        runtime_settings, db_session_factory, approver_java, f"广告工作流：暂停广告活动 {CAMPAIGN_ID}"
    )
    approver_worker = _worker(runtime_settings, db_session_factory, approver_java)
    assert await approver_worker.run_once() == approver_run
    approver_state = _state(db_session_factory, approver_run)
    assert approver_state["_run_status"] == "MANUAL"
    assert approver_state["result_summary"]["outcome"] == "PERMISSION_DENIED"
    assert "propose_campaign_pause" not in approver_state["allowed_tools"]
    assert "propose_campaign_pause" not in _tool_names(approver_java)


# --------------------------------------------------------------- anomaly
@pytest.mark.asyncio
async def test_anomaly_workflow_low_confidence_and_conflict_handoff_without_writes(
    runtime_settings, db_session_factory
) -> None:
    context = {
        "anomaly_id": ANOMALY_ID,
        "anomaly_type": "LATE_SHIPMENT",
        "order_id": ORDER_ID,
        "confidence": 0.3,
        "order_items": [{"id": ITEM_ID, "quantity": 1}],
    }

    def responder(**kwargs):
        if kwargs["tool_name"] == "get_anomaly_context":
            return ToolInvokeResult(status="OK", data=context)
        return None

    java = _java(responder)
    run_id = await _create_run(runtime_settings, db_session_factory, java, f"异常工作流：处理异常工单 {ANOMALY_ID}")
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "MANUAL"
    assert state["result_summary"]["outcome"] == "LOW_CONFIDENCE"
    assert "未执行任何写操作" in state["result_summary"]["content"]
    assert _tool_names(java) == ["get_anomaly_context"]

    context["confidence"] = 0.9
    context["evidence_conflict"] = True
    conflict_run = await _create_run(
        runtime_settings, db_session_factory, java, f"异常工作流：处理异常工单 {ANOMALY_ID}"
    )
    assert await worker.run_once() == conflict_run
    conflict_state = _state(db_session_factory, conflict_run)
    assert conflict_state["_run_status"] == "MANUAL"
    assert conflict_state["result_summary"]["outcome"] == "EVIDENCE_CONFLICT"
    assert _tool_names(java) == ["get_anomaly_context", "get_anomaly_context"]


@pytest.mark.asyncio
async def test_anomaly_workflow_rag_sop_citations_and_conflict(
    runtime_settings, db_session_factory
) -> None:
    java = _java(lambda **kwargs: None)
    knowledge = FakeKnowledge()
    worker = _worker(runtime_settings, db_session_factory, java, knowledge=knowledge)
    run_id = await _create_run(
        runtime_settings, db_session_factory, java, "异常工作流：查询延迟发货异常处理 SOP"
    )
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    assert state["result_summary"]["outcome"] == "ANOMALY_KNOWLEDGE"
    assert state["citations"]
    assert "参考依据" in state["result_summary"]["content"]
    assert "延迟发货异常处理 SOP" in state["result_summary"]["content"]
    assert knowledge.queries and knowledge.queries[0]["doc_type"] == "SOP"
    assert java.tool_calls == []

    conflict_worker = _worker(
        runtime_settings, db_session_factory, java, knowledge=FakeKnowledge(mode="conflict")
    )
    conflict_run = await _create_run(
        runtime_settings, db_session_factory, java, "异常工作流：查询延迟发货异常处理 SOP"
    )
    assert await conflict_worker.run_once() == conflict_run
    conflict_state = _state(db_session_factory, conflict_run)
    assert conflict_state["_run_status"] == "MANUAL"
    assert conflict_state["result_summary"]["outcome"] == "RAG_CONFLICT"


@pytest.mark.asyncio
async def test_anomaly_workflow_reship_approval_resume_verifies_without_auto_close(
    runtime_settings, db_session_factory
) -> None:
    context = {
        "anomaly_id": ANOMALY_ID,
        "anomaly_type": "LATE_SHIPMENT",
        "order_id": ORDER_ID,
        "confidence": 0.9,
        "conflict": False,
        "order_items": [{"id": ITEM_ID, "quantity": 2}],
    }
    verified = {"flag": True}

    def responder(**kwargs):
        if kwargs["tool_name"] == "get_anomaly_context":
            return ToolInvokeResult(status="OK", data=context)
        if kwargs["tool_name"] == "propose_reship":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_RESHIP)
        if kwargs["tool_name"] == "verify_anomaly_result":
            return ToolInvokeResult(
                status="OK",
                data={"verified": verified["flag"], "status": "RESOLVED" if verified["flag"] else "PENDING", "evidence": "ok"},
            )
        if kwargs["tool_name"] == "close_anomaly":
            return ToolInvokeResult(status="OK", data={"status": "CLOSED"})
        return None

    java = _java(responder)
    goal = f"异常工作流：为异常工单 {ANOMALY_ID} 补发，订单 {ORDER_ID}"
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal)
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "WAITING_APPROVAL"
    proposal = [c for c in java.tool_calls if c["tool_name"] == "propose_reship"][0]
    assert proposal["args"] == {
        "order_id": ORDER_ID,
        "items": [{"order_item_id": ITEM_ID, "quantity": 2}],
        "reason": "订单异常补发",
    }
    await _resume(
        db_session_factory,
        worker,
        _envelope("approval.executed", APPROVAL_RESHIP, {"action_type": "RESHIP_ORDER"}),
        run_id,
    )
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    assert state["result_summary"]["outcome"] == "RESHIP_ORDER_VERIFIED"
    assert "verify_anomaly_result" in _tool_names(java)
    assert "close_anomaly" not in _tool_names(java)
    assert len([c for c in java.tool_calls if c["tool_name"] == "propose_reship"]) == 1


@pytest.mark.asyncio
async def test_anomaly_workflow_contact_confirmation_resume_and_close_requires_verification(
    runtime_settings, db_session_factory
) -> None:
    context = {
        "anomaly_id": ANOMALY_ID,
        "anomaly_type": "LATE_SHIPMENT",
        "order_id": ORDER_ID,
        "confidence": 0.9,
        "conflict": False,
    }
    verified = {"flag": False}

    def responder(**kwargs):
        if kwargs["tool_name"] == "get_anomaly_context":
            return ToolInvokeResult(status="OK", data=context)
        if kwargs["tool_name"] == "contact_customer":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_CONTACT)
        if kwargs["tool_name"] == "verify_anomaly_result":
            return ToolInvokeResult(
                status="OK",
                data={"verified": verified["flag"], "status": "RESOLVED" if verified["flag"] else "PENDING"},
            )
        if kwargs["tool_name"] == "close_anomaly":
            return ToolInvokeResult(status="OK", data={"status": "CLOSED"})
        return None

    java = _java(responder)
    run_id = await _create_run(
        runtime_settings,
        db_session_factory,
        java,
        f"异常工作流：联系客户，订单 {ORDER_ID}，异常工单 {ANOMALY_ID}，内容 已加急处理",
    )
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "WAITING_CONFIRMATION"
    call = [c for c in java.tool_calls if c["tool_name"] == "contact_customer"][0]
    assert call["args"]["order_id"] == ORDER_ID
    assert call["args"]["anomaly_id"] == ANOMALY_ID
    assert call["args"]["content"] == "已加急处理"
    verified["flag"] = True
    await _resume(
        db_session_factory,
        worker,
        _envelope("approval.executed", APPROVAL_CONTACT, {"action_type": "CONTACT_CUSTOMER"}),
        run_id,
    )
    state = _state(db_session_factory, run_id)
    assert state["result_summary"]["outcome"] == "CONTACT_CUSTOMER_VERIFIED"
    assert len([c for c in java.tool_calls if c["tool_name"] == "contact_customer"]) == 1
    assert "close_anomaly" not in _tool_names(java)

    # Closing without verification is blocked and never calls close_anomaly.
    verified["flag"] = False
    close_run = await _create_run(runtime_settings, db_session_factory, java, f"异常工作流：关闭异常工单 {ANOMALY_ID}")
    assert await worker.run_once() == close_run
    close_state = _state(db_session_factory, close_run)
    assert close_state["_run_status"] == "MANUAL"
    assert close_state["result_summary"]["outcome"] == "CLOSE_BLOCKED_UNVERIFIED"
    assert "close_anomaly" not in _tool_names(java)

    # Verified close succeeds exactly once.
    verified["flag"] = True
    close_ok_run = await _create_run(runtime_settings, db_session_factory, java, f"异常工作流：关闭异常工单 {ANOMALY_ID}")
    assert await worker.run_once() == close_ok_run
    close_ok_state = _state(db_session_factory, close_ok_run)
    assert close_ok_state["_run_status"] == "SUCCEEDED"
    assert close_ok_state["result_summary"]["outcome"] == "ANOMALY_CLOSED"
    assert _tool_names(java).count("close_anomaly") == 1


# ------------------------------------------------------------- marketing
@pytest.mark.asyncio
async def test_marketing_workflow_flash_plan_draft_only_and_coupon_publish_resume(
    runtime_settings, db_session_factory
) -> None:
    def responder(**kwargs):
        if kwargs["tool_name"] == "create_flash_sale_plan":
            return ToolInvokeResult(status="OK", data={"activity_id": ACTIVITY_ID, "status": "DRAFT"})
        if kwargs["tool_name"] == "propose_coupon_publish":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_COUPON_PUBLISH)
        if kwargs["tool_name"] == "analyze_coupon_performance":
            return ToolInvokeResult(
                status="OK", data={"coupon_id": COUPON_ID, "status": "ACTIVE", "total_quantity": 100, "remaining_quantity": 100}
            )
        return None

    java = _java(responder)
    plan_payload = {
        "name": "双旦秒杀",
        "start_at": "2026-12-29T00:00:00Z",
        "end_at": "2026-12-31T00:00:00Z",
        "items": [
            {
                "sku_id": SKU_ID,
                "sale_price_cents": 6900,
                "activity_stock": 50,
                "per_user_limit": 2,
            }
        ],
    }
    import json

    goal = "营销工作流：创建秒杀活动计划 " + json.dumps(plan_payload, ensure_ascii=False)
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal)
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    assert state["workflow"] == "marketing_ops"
    assert state["injected_skills"] == ["marketing_ops"]
    assert state["result_summary"]["outcome"] == "FLASH_SALE_PLAN_DRAFT"
    assert "未发布" in state["result_summary"]["content"] and "未增加库存" in state["result_summary"]["content"]
    plan_call = [c for c in java.tool_calls if c["tool_name"] == "create_flash_sale_plan"][0]
    assert plan_call["args"]["items"][0]["sku_id"] == SKU_ID
    assert not any(name.startswith("propose_") for name in _tool_names(java))

    publish_run = await _create_run(
        runtime_settings, db_session_factory, java, f"营销工作流：发布优惠券 {COUPON_ID}"
    )
    assert await worker.run_once() == publish_run
    publish_state = _state(db_session_factory, publish_run)
    assert publish_state["_run_status"] == "WAITING_APPROVAL"
    assert len([c for c in java.tool_calls if c["tool_name"] == "propose_coupon_publish"]) == 1
    await _resume(
        db_session_factory,
        worker,
        _envelope("approval.executed", APPROVAL_COUPON_PUBLISH, {"action_type": "PUBLISH_COUPON"}),
        publish_run,
    )
    publish_state = _state(db_session_factory, publish_run)
    assert publish_state["result_summary"]["outcome"] == "COUPON_PUBLISHED"
    assert publish_state["result_summary"]["verification"]["verified"] is True
    assert len([c for c in java.tool_calls if c["tool_name"] == "propose_coupon_publish"]) == 1


@pytest.mark.asyncio
async def test_marketing_workflow_coupon_quantity_approval_and_flash_pause_confirmation(
    runtime_settings, db_session_factory
) -> None:
    state_box = {"coupon_status": "ACTIVE", "total_quantity": 100, "flash_status": "ACTIVE"}

    def responder(**kwargs):
        name = kwargs["tool_name"]
        if name == "propose_coupon_quantity_increase":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_COUPON_QTY)
        if name == "analyze_coupon_performance":
            return ToolInvokeResult(
                status="OK",
                data={
                    "coupon_id": COUPON_ID,
                    "status": state_box["coupon_status"],
                    "total_quantity": state_box["total_quantity"],
                    "remaining_quantity": state_box["total_quantity"],
                },
            )
        if name == "pause_flash_sale":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id="19191919-1111-7111-8111-191919191919")
        if name == "get_flash_sale_performance":
            return ToolInvokeResult(
                status="OK", data={"activity_id": ACTIVITY_ID, "status": state_box["flash_status"], "activity_stock": 80}
            )
        return None

    java = _java(responder)
    run_id = await _create_run(
        runtime_settings,
        db_session_factory,
        java,
        f"营销工作流：增加优惠券 {COUPON_ID} 发放数量 50",
    )
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "WAITING_APPROVAL"
    call = [c for c in java.tool_calls if c["tool_name"] == "propose_coupon_quantity_increase"][0]
    assert call["args"] == {"coupon_id": COUPON_ID, "delta": 50}
    state_box["total_quantity"] = 150
    await _resume(
        db_session_factory,
        worker,
        _envelope("approval.executed", APPROVAL_COUPON_QTY, {"action_type": "INCREASE_COUPON_QUANTITY"}),
        run_id,
    )
    state = _state(db_session_factory, run_id)
    assert state["result_summary"]["outcome"] == "COUPON_QUANTITY_UPDATED"
    assert state["result_summary"]["verification"]["observed_quantity"] == 150
    assert len([c for c in java.tool_calls if c["tool_name"] == "propose_coupon_quantity_increase"]) == 1

    flash_run = await _create_run(
        runtime_settings, db_session_factory, java, f"营销工作流：暂停秒杀活动 {ACTIVITY_ID}"
    )
    assert await worker.run_once() == flash_run
    flash_state = _state(db_session_factory, flash_run)
    assert flash_state["_run_status"] == "WAITING_CONFIRMATION"
    state_box["flash_status"] = "PAUSED"
    await _resume(
        db_session_factory,
        worker,
        _envelope("approval.executed", "19191919-1111-7111-8111-191919191919", {"action_type": "PAUSE_FLASH_SALE"}),
        flash_run,
    )
    flash_state = _state(db_session_factory, flash_run)
    assert flash_state["result_summary"]["outcome"] == "FLASH_SALE_PAUSED"
    assert len([c for c in java.tool_calls if c["tool_name"] == "pause_flash_sale"]) == 1


@pytest.mark.asyncio
async def test_marketing_workflow_risk_evidence_conflict_and_approver_readonly(
    runtime_settings, db_session_factory
) -> None:
    risk_mode = {"conflict": False}

    def responder(**kwargs):
        name = kwargs["tool_name"]
        if name == "check_promotion_risk":
            return ToolInvokeResult(
                status="OK",
                data={
                    "risk_level": "MEDIUM",
                    "risks": ["折扣叠加风险"],
                    "evidence": {"rule": "MAX_DISCOUNT"},
                    "conflict": risk_mode["conflict"],
                },
            )
        if name == "propose_coupon_publish":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_COUPON_PUBLISH)
        return None

    java = _java(responder)
    run_id = await _create_run(
        runtime_settings, db_session_factory, java, f"营销工作流：检查优惠券 {COUPON_ID} 促销风险"
    )
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["result_summary"]["outcome"] == "PROMOTION_RISK"
    assert "折扣叠加风险" in state["result_summary"]["content"]
    assert state["result_summary"]["citations"]

    risk_mode["conflict"] = True
    conflict_run = await _create_run(
        runtime_settings, db_session_factory, java, f"营销工作流：检查优惠券 {COUPON_ID} 促销风险"
    )
    assert await worker.run_once() == conflict_run
    conflict_state = _state(db_session_factory, conflict_run)
    assert conflict_state["_run_status"] == "MANUAL"
    assert conflict_state["result_summary"]["outcome"] == "PROMOTION_RISK_CONFLICT"
    assert "propose_coupon_publish" not in _tool_names(java)

    approver_java = _java(responder, roles=["APPROVER"])
    approver_run = await _create_run(
        runtime_settings, db_session_factory, approver_java, f"营销工作流：发布优惠券 {COUPON_ID}"
    )
    approver_worker = _worker(runtime_settings, db_session_factory, approver_java)
    assert await approver_worker.run_once() == approver_run
    approver_state = _state(db_session_factory, approver_run)
    assert approver_state["_run_status"] == "MANUAL"
    assert approver_state["result_summary"]["outcome"] == "PERMISSION_DENIED"
    assert "propose_coupon_publish" not in approver_state["allowed_tools"]
    assert "propose_coupon_publish" not in _tool_names(approver_java)


@pytest.mark.asyncio
async def test_product_workflow_advisory_needs_human_continues_to_hitl_and_policy_rag_citations(
    runtime_settings, db_session_factory
) -> None:
    def responder(**kwargs):
        if kwargs["tool_name"] == "propose_product_publish":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_PRODUCT)
        return None

    java = _java(responder)
    run_id = await _create_run(runtime_settings, db_session_factory, java, f"商品工作流：发布商品 {PRODUCT_ID}")
    script = [
        FakeTurn(
            kind="structured",
            structured_output={
                "summary": "未包含工具返回/执行回执，无法确认发布是否已执行",
                "risk_notes": ["缺少执行回执"],
                "needs_human": True,
            },
        )
    ]
    worker = _worker(runtime_settings, db_session_factory, java, script=script)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "WAITING_APPROVAL"
    assert state["product_workflow"]["stage"] == "WAITING_PUBLISH_APPROVAL"
    assert "propose_product_publish" in _tool_names(java)
    analysis = state["model_analysis"]
    assert analysis["needs_human"] is False
    assert analysis["handoff_suppressed"] is True
    assert "缺少执行回执" in analysis["risk_notes"]
    assert any("模型分析建议人工复核" in note for note in analysis["risk_notes"])

    knowledge = FakeKnowledge()
    policy_worker = _worker(runtime_settings, db_session_factory, java, knowledge=knowledge)
    policy_run = await _create_run(
        runtime_settings, db_session_factory, java, "商品工作流：查询商品发布政策规则"
    )
    assert await policy_worker.run_once() == policy_run
    policy_state = _state(db_session_factory, policy_run)
    assert policy_state["_run_status"] == "SUCCEEDED"
    assert policy_state["result_summary"]["outcome"] == "PRODUCT_POLICY"
    assert policy_state["citations"]
    assert "参考依据" in policy_state["result_summary"]["content"]
    assert knowledge.queries and knowledge.queries[-1]["doc_type"] == "POLICY"


@pytest.mark.asyncio
async def test_product_workflow_create_draft_with_category_uuid_and_model_needs_human(
    runtime_settings, db_session_factory
) -> None:
    draft_args: dict[str, Any] = {}

    def responder(**kwargs):
        name = kwargs["tool_name"]
        if name == "create_product_draft":
            draft_args.update(kwargs["args"])
            return ToolInvokeResult(
                status="OK",
                data={"id": PRODUCT_ID, "product_id": PRODUCT_ID, "status": "DRAFT", "title": draft_args.get("title")},
            )
        if name == "get_product":
            return ToolInvokeResult(
                status="OK",
                data={"id": PRODUCT_ID, "title": draft_args.get("title"), "status": "DRAFT"},
            )
        return None

    java = _java(responder)
    payload = {"title": "真实模型草稿测试", "category_id": CATEGORY_ID, "brand": "Demo"}
    goal = "商品工作流：创建商品草稿 " + json.dumps(payload, ensure_ascii=False)
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal)
    prompts: list[str] = []

    def script(request: ModelRequest) -> FakeTurn:
        prompts.append(request.messages[0].content)
        return FakeTurn(
            kind="structured",
            structured_output={
                "summary": "未包含工具返回/执行回执，无法确认草稿是否已创建",
                "risk_notes": ["尚未执行，缺少工具回执"],
                "needs_human": True,
            },
        )

    worker = _worker(runtime_settings, db_session_factory, java, script=script)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    assert state["result_summary"]["outcome"] == "DRAFT_VERIFIED"
    assert "create_product_draft" in _tool_names(java)
    assert draft_args == payload
    assert "product_id" not in draft_args
    assert "product_id" not in state["entities"]
    analysis = state["model_analysis"]
    assert analysis["needs_human"] is False
    assert analysis["handoff_suppressed"] is True
    assert "尚未执行，缺少工具回执" in analysis["risk_notes"]
    assert any("模型分析建议人工复核" in note for note in analysis["risk_notes"])
    assert prompts and "不得仅因尚未执行" in prompts[0] and "没有工具返回或执行回执" in prompts[0]


@pytest.mark.asyncio
async def test_product_draft_resume_looks_up_created_product_by_spu_code(
    runtime_settings, db_session_factory
) -> None:
    spu = "SPU-RESUME-LOOKUP-1"
    seen_list_keyword: list[str] = []

    def responder(**kwargs):
        name = kwargs["tool_name"]
        if name == "create_product_draft":
            return ToolInvokeResult(status="WAITING_HUMAN", approval_id=APPROVAL_PRODUCT)
        if name == "list_products":
            seen_list_keyword.append(str(kwargs["args"].get("keyword")))
            return ToolInvokeResult(
                status="OK",
                data={
                    "items": [
                        {"id": PRODUCT_ID, "product_id": PRODUCT_ID, "spu_code": spu, "title": "回查商品"}
                    ],
                    "total": 1,
                },
            )
        if name == "get_product":
            assert kwargs["args"]["product_id"] == PRODUCT_ID
            return ToolInvokeResult(
                status="OK",
                data={"id": PRODUCT_ID, "status": "DRAFT", "current_version_no": 1, "skus": [{"id": SKU_ID}]},
            )
        return None

    java = _java(responder)
    payload = {
        "spu_code": spu,
        "category_id": CATEGORY_ID,
        "title": "回查商品",
        "skus": [{"sku_code": f"{spu}-S1", "price_cents": 1999, "cost_cents": 800}],
    }
    run_id = await _create_run(
        runtime_settings, db_session_factory, java,
        "商品工作流：创建商品草稿 " + json.dumps(payload, ensure_ascii=False),
    )
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "WAITING_CONFIRMATION"
    assert state["product_workflow"]["pending_action"]["args"]["spu_code"] == spu

    # approval.executed payload intentionally has no product_id/biz_id for draft creation.
    await _resume(
        db_session_factory,
        worker,
        _envelope("approval.executed", APPROVAL_PRODUCT, {"action_type": "CREATE_PRODUCT_DRAFT"}),
        run_id,
    )
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    assert state["result_summary"]["outcome"] == "DRAFT_VERIFIED"
    assert state["result_summary"]["verification"]["verified"] is True
    assert state["result_summary"]["verification"]["product_id"] == PRODUCT_ID
    assert seen_list_keyword == [spu]
    assert _tool_names(java) == ["create_product_draft", "list_products", "get_product"]


@pytest.mark.asyncio
async def test_ads_workflow_anomaly_explain_cites_metrics_summary_and_findings(
    runtime_settings, db_session_factory
) -> None:
    finding_id = "abababab-1111-7111-8111-abababababab"

    def responder(**kwargs):
        if kwargs["tool_name"] == "explain_ad_anomaly":
            return ToolInvokeResult(
                status="OK",
                data={
                    "campaign_id": CAMPAIGN_ID,
                    "campaign": {"id": CAMPAIGN_ID, "status": "ACTIVE", "budget_cents": 10000},
                    "metrics_summary": {"spend_cents": 20000, "revenue_cents": 1000, "roas": 0.05},
                    "findings": [
                        {"id": finding_id, "anomaly_type": "HIGH_SPEND_NO_CONVERSION", "severity": "HIGH"}
                    ],
                    "finding_count": 1,
                },
            )
        return None

    java = _java(responder)
    run_id = await _create_run(
        runtime_settings, db_session_factory, java,
        f"广告工作流：解释广告异常，广告活动 {CAMPAIGN_ID}",
    )
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    summary = state["result_summary"]
    assert summary["outcome"] == "AD_ANOMALY_EXPLAINED"
    assert "metrics_summary" in summary["content"] and "0.05" in summary["content"]
    assert summary["citations"]
    evidence = summary["citations"][0]["data"]
    assert evidence["metrics_summary"]["spend_cents"] == 20000
    assert evidence["findings"][0]["id"] == finding_id


@pytest.mark.asyncio
async def test_product_list_with_category_uuid_does_not_call_get_product(
    runtime_settings, db_session_factory
) -> None:
    java = _java()
    goal = "商品工作流：查询商品列表 " + json.dumps({"category_id": CATEGORY_ID, "page": 1}, ensure_ascii=False)
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal)
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    assert _tool_names(java) == ["list_products"]
    assert java.tool_calls[0]["args"] == {"category_id": CATEGORY_ID, "page": 1}
    assert "product_id" not in state["entities"]


@pytest.mark.asyncio
async def test_all_workflows_suppress_advisory_needs_human_and_keep_hitl(
    runtime_settings, db_session_factory
) -> None:
    advisory_turn = {
        "summary": "未包含工具返回/执行回执，无法确认动作是否已执行",
        "risk_notes": ["缺少工具回执"],
        "needs_human": True,
    }

    # Inventory purchase proposal continues to real HITL.
    inv_java = _java(_waiting("propose_purchase_order", APPROVAL_PURCHASE))
    inv_run = await _create_run(
        runtime_settings, db_session_factory, inv_java,
        f"库存工作流：为 SKU {SKU_ID} 提交采购单，数量 20，供应商 测试供应商，预计到货 2026-12-31",
    )
    inv_worker = _worker(
        runtime_settings, db_session_factory, inv_java,
        script=[FakeTurn(kind="structured", structured_output=advisory_turn)],
    )
    assert await inv_worker.run_once() == inv_run
    inv_state = _state(db_session_factory, inv_run)
    assert inv_state["_run_status"] == "WAITING_APPROVAL"
    assert "propose_purchase_order" in _tool_names(inv_java)
    assert inv_state["model_analysis"]["needs_human"] is False
    assert inv_state["model_analysis"]["handoff_suppressed"] is True
    assert any("模型分析建议人工复核" in note for note in inv_state["model_analysis"]["risk_notes"])

    # Ads pause proposal continues to real HITL.
    ads_java = _java(_waiting("propose_campaign_pause", APPROVAL_AD_PAUSE))
    ads_run = await _create_run(
        runtime_settings, db_session_factory, ads_java, f"广告工作流：暂停广告活动 {CAMPAIGN_ID}"
    )
    ads_worker = _worker(
        runtime_settings, db_session_factory, ads_java,
        script=[FakeTurn(kind="structured", structured_output=advisory_turn)],
    )
    assert await ads_worker.run_once() == ads_run
    ads_state = _state(db_session_factory, ads_run)
    assert ads_state["_run_status"] == "WAITING_APPROVAL"
    assert "propose_campaign_pause" in _tool_names(ads_java)
    assert ads_state["model_analysis"]["needs_human"] is False
    assert ads_state["model_analysis"]["handoff_suppressed"] is True

    # Marketing coupon publish proposal continues to real HITL.
    mkt_java = _java(_waiting("propose_coupon_publish", APPROVAL_COUPON_PUBLISH))
    mkt_run = await _create_run(
        runtime_settings, db_session_factory, mkt_java, f"营销工作流：发布优惠券 {COUPON_ID}"
    )
    mkt_worker = _worker(
        runtime_settings, db_session_factory, mkt_java,
        script=[FakeTurn(kind="structured", structured_output=advisory_turn)],
    )
    assert await mkt_worker.run_once() == mkt_run
    mkt_state = _state(db_session_factory, mkt_run)
    assert mkt_state["_run_status"] == "WAITING_APPROVAL"
    assert "propose_coupon_publish" in _tool_names(mkt_java)
    assert mkt_state["model_analysis"]["needs_human"] is False
    assert mkt_state["model_analysis"]["handoff_suppressed"] is True

    # Anomaly save plan succeeds instead of MANUAL handoff.
    context = {
        "anomaly_id": ANOMALY_ID,
        "anomaly_type": "LATE_SHIPMENT",
        "order_id": ORDER_ID,
        "confidence": 0.9,
        "conflict": False,
    }

    def anomaly_responder(**kwargs):
        if kwargs["tool_name"] == "get_anomaly_context":
            return ToolInvokeResult(status="OK", data=context)
        if kwargs["tool_name"] == "save_anomaly_plan":
            return ToolInvokeResult(status="OK", data={"anomaly_id": ANOMALY_ID, "status": "SAVED"})
        return None

    anom_java = _java(anomaly_responder)
    anom_run = await _create_run(
        runtime_settings, db_session_factory, anom_java,
        f"异常工作流：为异常工单 {ANOMALY_ID} 保存处理方案",
    )
    anom_worker = _worker(
        runtime_settings, db_session_factory, anom_java,
        script=[FakeTurn(kind="structured", structured_output=advisory_turn)],
    )
    assert await anom_worker.run_once() == anom_run
    anom_state = _state(db_session_factory, anom_run)
    assert anom_state["_run_status"] == "SUCCEEDED"
    assert anom_state["result_summary"]["outcome"] == "ANOMALY_PLAN_SAVED"
    assert "save_anomaly_plan" in _tool_names(anom_java)
    assert anom_state["model_analysis"]["needs_human"] is False
    assert anom_state["model_analysis"]["handoff_suppressed"] is True


@pytest.mark.asyncio
async def test_payload_category_and_sku_uuids_are_not_misassigned_across_workflows(
    runtime_settings, db_session_factory
) -> None:
    # Inventory list with only category_id must not treat it as a SKU identifier.
    inv_java = _java()
    inv_run = await _create_run(
        runtime_settings, db_session_factory, inv_java,
        "库存工作流：查询库存列表 " + json.dumps({"category_id": CATEGORY_ID}, ensure_ascii=False),
    )
    inv_worker = _worker(runtime_settings, db_session_factory, inv_java)
    assert await inv_worker.run_once() == inv_run
    inv_state = _state(db_session_factory, inv_run)
    assert inv_state["_run_status"] == "SUCCEEDED"
    assert _tool_names(inv_java) == ["get_inventory"]
    assert "sku_id" not in inv_state["entities"]

    # Ads performance with category_id payload must not pass it as campaign_id.
    ads_java = _java()
    ads_run = await _create_run(
        runtime_settings, db_session_factory, ads_java,
        "广告工作流：查询广告表现 2026-12-01 到 2026-12-07 "
        + json.dumps({"category_id": CATEGORY_ID}, ensure_ascii=False),
    )
    ads_worker = _worker(runtime_settings, db_session_factory, ads_java)
    assert await ads_worker.run_once() == ads_run
    ads_state = _state(db_session_factory, ads_run)
    assert ads_state["_run_status"] == "SUCCEEDED"
    assert _tool_names(ads_java) == ["query_ad_performance"]
    assert "campaign_id" not in ads_java.tool_calls[0]["args"]
    assert "campaign_id" not in ads_state["entities"]

    # Anomaly ticket list with category_id payload must not call get_anomaly_context.
    anom_java = _java()
    anom_run = await _create_run(
        runtime_settings, db_session_factory, anom_java,
        "异常工作流：查询异常工单列表 " + json.dumps({"category_id": CATEGORY_ID}, ensure_ascii=False),
    )
    anom_worker = _worker(runtime_settings, db_session_factory, anom_java)
    assert await anom_worker.run_once() == anom_run
    anom_state = _state(db_session_factory, anom_run)
    assert anom_state["_run_status"] == "SUCCEEDED"
    assert _tool_names(anom_java) == ["list_anomaly_tickets"]
    assert "anomaly_id" not in anom_state["entities"]

    # Marketing plan items' sku_id/category_id must not become activity_id/coupon_id.
    mkt_java = _java()
    plan_payload = {
        "name": "UUID 校验秒杀",
        "start_at": "2026-12-29T00:00:00Z",
        "end_at": "2026-12-31T00:00:00Z",
        "items": [
            {
                "sku_id": SKU_ID,
                "sale_price_cents": 6900,
                "activity_stock": 50,
                "per_user_limit": 2,
            }
        ],
        "category_id": CATEGORY_ID,
    }
    mkt_run = await _create_run(
        runtime_settings, db_session_factory, mkt_java,
        "营销工作流：创建秒杀活动计划 " + json.dumps(plan_payload, ensure_ascii=False),
    )
    mkt_worker = _worker(runtime_settings, db_session_factory, mkt_java)
    assert await mkt_worker.run_once() == mkt_run
    mkt_state = _state(db_session_factory, mkt_run)
    assert mkt_state["_run_status"] == "SUCCEEDED"
    assert mkt_state["result_summary"]["outcome"] == "FLASH_SALE_PLAN_DRAFT"
    assert mkt_state["entities"].get("sku_id") == SKU_ID
    assert mkt_state["entities"].get("activity_id") is None
    assert mkt_state["entities"].get("coupon_id") is None


@pytest.mark.asyncio
async def test_anomaly_workflow_save_plan_draft_without_close(runtime_settings, db_session_factory) -> None:
    context = {
        "anomaly_id": ANOMALY_ID,
        "anomaly_type": "LATE_SHIPMENT",
        "order_id": ORDER_ID,
        "confidence": 0.9,
        "conflict": False,
    }

    def responder(**kwargs):
        if kwargs["tool_name"] == "get_anomaly_context":
            return ToolInvokeResult(status="OK", data=context)
        if kwargs["tool_name"] == "save_anomaly_plan":
            return ToolInvokeResult(status="OK", data={"anomaly_id": ANOMALY_ID, "status": "SAVED"})
        return None

    java = _java(responder)
    run_id = await _create_run(
        runtime_settings, db_session_factory, java, f"异常工作流：为异常工单 {ANOMALY_ID} 保存处理方案"
    )
    worker = _worker(runtime_settings, db_session_factory, java)
    assert await worker.run_once() == run_id
    state = _state(db_session_factory, run_id)
    assert state["_run_status"] == "SUCCEEDED"
    assert state["result_summary"]["outcome"] == "ANOMALY_PLAN_SAVED"
    plans = [c for c in java.tool_calls if c["tool_name"] == "save_anomaly_plan"]
    assert len(plans) == 1
    steps = plans[0]["args"]["plan_json"]["steps"]
    assert steps and steps[0]["action_type"] == "EXPEDITE_WAREHOUSE"
    assert "close_anomaly" not in _tool_names(java)
