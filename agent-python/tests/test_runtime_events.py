from __future__ import annotations

import asyncio
import json
import os
import time
import uuid
from datetime import timedelta

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import select

from app.core.auth import AuthenticatedUser
from app.core.ids import new_uuid7_str
from app.factory import create_app
from app.model_gateway.contracts import FakeTurn, ToolCallRequest
from app.model_gateway.fake import FakeModelProvider
from app.model_gateway.gateway import ModelGateway
from app.models.entities import AgentCheckpoint, AgentRun, AgentRunEvent, AgentRunWait
from app.runtime.credentials import token_cipher_from_settings
from app.runtime.events import (
    EVENT_EXCHANGE,
    EVENT_QUEUE,
    RabbitMQEventConsumerThread,
    RuntimeEventConsumer,
)
from app.runtime.run_service import RunService
from app.runtime.time_utils import utc_now
from app.runtime.worker import RuntimeWorker
from app.schemas.runtime import RunCreateRequest
from app.tools.contracts import ToolInvokeResult
from app.tools.registry import load_tool_registry
from tests.runtime_helpers import FakeJavaClient

STORE_ID = "aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa"
USER_ID = "bbbbbbbb-bbbb-7bbb-8bbb-bbbbbbbbbbbb"
SKU_ID = "cccccccc-cccc-7ccc-8ccc-cccccccccccc"


async def _create_run(runtime_settings, session_factory, java, goal="事件等待"):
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


def test_waiting_event_wakeup_matches_correlation_and_duplicate_is_idempotent(
    runtime_settings, db_session_factory
) -> None:
    java = FakeJavaClient()
    run_id = asyncio.run(_create_run(runtime_settings, db_session_factory, java))
    order_id = str(uuid.uuid4())
    logistics_id = str(uuid.uuid4())
    now = utc_now()
    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        run.status = "WAITING_EVENT"
        run.progress = 40
        session.add(
            AgentRunWait(
                id=new_uuid7_str(),
                run_id=run_id,
                wait_type="EVENT",
                event_type="logistics.updated",
                correlation_key=order_id,
                status="WAITING",
                expires_at=now + timedelta(hours=1),
                resolved_at=None,
                created_at=now,
                updated_at=now,
            )
        )
        session.commit()

    consumer = RuntimeEventConsumer(session_factory=db_session_factory)
    envelope = {
        "event_id": str(uuid.uuid4()),
        "event_type": "logistics.updated",
        "occurred_at": "2026-12-27T10:00:00Z",
        "trace_id": str(uuid.uuid4()),
        "store_id": STORE_ID,
        "aggregate_type": "LOGISTICS",
        "aggregate_id": logistics_id,
        "aggregate_version": 1,
        "payload": {
            "logistics_id": logistics_id,
            "order_id": order_id,
            "status": "IN_TRANSIT",
            "event_time": "2026-12-27T09:00:00Z",
        },
    }
    assert consumer.handle_envelope(envelope) is True
    with db_session_factory() as session:
        run = session.get(AgentRun, run_id)
        assert run.status == "RESUMING"
        wait = session.execute(select(AgentRunWait).where(AgentRunWait.run_id == run_id)).scalar_one()
        assert wait.status == "RESOLVED"
        event_count = len(
            session.execute(select(AgentRunEvent).where(AgentRunEvent.run_id == run_id)).scalars().all()
        )
        checkpoint_count = len(
            session.execute(select(AgentCheckpoint).where(AgentCheckpoint.run_id == run_id)).scalars().all()
        )
    assert consumer.handle_envelope(envelope) is False
    # Malformed envelope ignored.
    assert consumer.handle_envelope({"event_type": "bad"}) is False
    with db_session_factory() as session:
        assert len(
            session.execute(select(AgentRunEvent).where(AgentRunEvent.run_id == run_id)).scalars().all()
        ) == event_count
        assert len(
            session.execute(select(AgentCheckpoint).where(AgentCheckpoint.run_id == run_id)).scalars().all()
        ) == checkpoint_count

    worker = RuntimeWorker(
        settings=runtime_settings,
        session_factory=db_session_factory,
        registry=load_tool_registry(),
        java_client=java,
        model_gateway=ModelGateway(FakeModelProvider(script=[FakeTurn(kind="text", content="已根据物流事件处理")])),
    )
    assert asyncio.run(worker.run_once()) == run_id
    with db_session_factory() as session:
        assert session.get(AgentRun, run_id).status == "SUCCEEDED"


def test_rabbitmq_unavailable_does_not_crash_startup(runtime_settings, rsa_keypair, db_engine) -> None:
    settings = runtime_settings.model_copy(
        update={
            "rabbitmq_url": "amqp://guest:guest@127.0.0.1:59999/%2f",
            "agent_worker_enabled": False,
            "agent_scheduler_enabled": False,
            "agent_consumer_enabled": True,
            "agent_consumer_reconnect_seconds": 0.1,
        }
    )
    app = create_app(settings, configure_logging=False, start_background_tasks=True)
    with TestClient(app) as client:
        response = client.get("/health")
        assert response.status_code == 200
        time.sleep(0.2)
        assert client.get("/api/agent/health").status_code == 200
        background = app.state.runtime_background
        assert background._consumer is not None
        assert not background._consumer.connected.is_set()
    assert app.state.runtime_background._consumer is None


def _rabbit_candidates() -> list[str]:
    candidates = [
        os.environ.get("SHOPOPS_TEST_RABBITMQ_URL"),
        os.environ.get("RABBITMQ_URL"),
        "amqp://shopops:change-me-rabbitmq-password@127.0.0.1:5672/%2f",
    ]
    return [item for item in candidates if item]


def _connect_rabbit(url: str):
    import pika

    return pika.BlockingConnection(pika.URLParameters(url))


@pytest.mark.asyncio
async def test_rabbitmq_consumer_declares_durable_queue_and_processes_event(
    runtime_settings, rsa_keypair, db_engine, db_session_factory
) -> None:
    rabbit_url = None
    for candidate in _rabbit_candidates():
        try:
            connection = _connect_rabbit(candidate)
            connection.close()
            rabbit_url = candidate
            break
        except Exception:
            continue
    if rabbit_url is None:
        pytest.skip("RabbitMQ unavailable for integration test")

    approval_id = str(uuid.uuid4())
    java = FakeJavaClient(
        tool_results={
            "propose_purchase_order": ToolInvokeResult(status="WAITING_HUMAN", approval_id=approval_id)
        }
    )
    run_id = await _create_run(runtime_settings, db_session_factory, java, goal="RabbitMQ 审批事件")
    worker = RuntimeWorker(
        settings=runtime_settings,
        session_factory=db_session_factory,
        registry=load_tool_registry(),
        java_client=java,
        model_gateway=ModelGateway(
            FakeModelProvider(
                script=[
                    FakeTurn(
                        kind="tool_calls",
                        content="",
                        tool_calls=[
                            ToolCallRequest(
                                call_id="call-rabbit-1",
                                name="propose_purchase_order",
                                arguments={"sku_id": SKU_ID, "quantity": 2, "supplier": "供应商A", "expected_at": "2026-12-31T00:00:00Z"},
                            )
                        ],
                    ),
                    FakeTurn(kind="text", content="RabbitMQ 事件恢复完成"),
                ]
            )
        ),
    )
    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        assert session.get(AgentRun, run_id).status == "WAITING_APPROVAL"

    consumer_handler = RuntimeEventConsumer(session_factory=db_session_factory)
    # A dedicated durable test queue bound to the real exchange avoids racing with any
    # concurrently running compose agent-python consumer on shopops.agent.events.
    test_queue = f"{EVENT_QUEUE}.test-{uuid.uuid4().hex[:10]}"
    thread = RabbitMQEventConsumerThread(
        rabbitmq_url=rabbit_url,
        handler=consumer_handler,
        reconnect_seconds=0.2,
        queue_name=test_queue,
    )
    thread.start()
    try:
        assert thread.connected.wait(timeout=5.0)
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
        publish_connection = _connect_rabbit(rabbit_url)
        try:
            channel = publish_connection.channel()
            # Fixed durable exchange/queue are declared and compatible; the test queue
            # receives its own copy of the routed event.
            channel.exchange_declare(
                exchange=EVENT_EXCHANGE,
                exchange_type="topic",
                durable=True,
                auto_delete=False,
            )
            declared = channel.queue_declare(queue=EVENT_QUEUE, durable=True, auto_delete=False)
            assert declared.method.queue == EVENT_QUEUE
            declared_test = channel.queue_declare(queue=test_queue, passive=True)
            assert declared_test.method.queue == test_queue
            channel.basic_publish(
                exchange=EVENT_EXCHANGE,
                routing_key="approval.executed",
                body=json.dumps(envelope, ensure_ascii=False).encode("utf-8"),
                properties=None,
            )
        finally:
            publish_connection.close()

        deadline = time.time() + 8.0
        status = None
        while time.time() < deadline:
            with db_session_factory() as session:
                status = session.get(AgentRun, run_id).status
            if status == "RESUMING":
                break
            time.sleep(0.1)
        assert status == "RESUMING"
        with db_session_factory() as session:
            event_count = len(
                session.execute(select(AgentRunEvent).where(AgentRunEvent.run_id == run_id)).scalars().all()
            )
        # Publish duplicate; applies once.
        publish_connection = _connect_rabbit(rabbit_url)
        try:
            channel = publish_connection.channel()
            channel.basic_publish(
                exchange=EVENT_EXCHANGE,
                routing_key="approval.executed",
                body=json.dumps(envelope, ensure_ascii=False).encode("utf-8"),
                properties=None,
            )
        finally:
            publish_connection.close()
        time.sleep(0.8)
        with db_session_factory() as session:
            assert len(
                session.execute(select(AgentRunEvent).where(AgentRunEvent.run_id == run_id)).scalars().all()
            ) == event_count
    finally:
        thread.stop()
        cleanup_connection = _connect_rabbit(rabbit_url)
        try:
            cleanup_connection.channel().queue_delete(queue=test_queue)
        finally:
            cleanup_connection.close()

    assert await worker.run_once() == run_id
    with db_session_factory() as session:
        assert session.get(AgentRun, run_id).status == "SUCCEEDED"
