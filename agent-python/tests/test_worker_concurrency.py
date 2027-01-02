"""Tests for concurrent worker pool and same-conversation FIFO claim guard."""
from __future__ import annotations

import asyncio
from datetime import datetime, timedelta, timezone
from types import SimpleNamespace

from cryptography.fernet import Fernet
from pydantic import SecretStr

from app.models.entities import AgentCheckpoint, AgentRun
from app.runtime.background import BackgroundRuntime
from app.runtime.worker import RuntimeWorker

_TEST_KEY = SecretStr(Fernet.generate_key().decode())


def test_background_runtime_spawns_configured_worker_pool():
    settings = SimpleNamespace(
        agent_worker_enabled=True,
        agent_worker_concurrency=3,
        agent_scheduler_enabled=False,
        agent_consumer_enabled=False,
        agent_worker_poll_interval_seconds=0.05,
        agent_active_timeout_seconds=60,
        agent_token_encryption_key=_TEST_KEY,
    )
    runtime = BackgroundRuntime(
        settings=settings,
        session_factory=lambda: None,
        registry=SimpleNamespace(),
        java_client=SimpleNamespace(),
        model_gateway=SimpleNamespace(),
    )

    async def run():
        await runtime.start()
        try:
            assert len(runtime.workers) == 3
            ids = {w.worker_id for w in runtime.workers}
            assert ids == {"worker-pool-1", "worker-pool-2", "worker-pool-3"}
            assert runtime.worker is runtime.workers[0]
        finally:
            await runtime.stop()

    asyncio.run(run())


def test_claim_next_run_parallel_across_conversations_fifo_within_same(db_session_factory):
    base = datetime(2026, 12, 30, 12, 0, 0, tzinfo=timezone.utc)
    store = "00000000-0000-7000-8000-0000000000aa"
    conv_a = "00000000-0000-7000-8000-00000000ca01"
    conv_b = "00000000-0000-7000-8000-00000000cb02"

    with db_session_factory() as s:
        def add(rid, cid, sec):
            t = base + timedelta(seconds=sec)
            s.add(
                AgentRun(
                    id=rid,
                    store_id=store,
                    user_id="u-1",
                    conversation_id=cid,
                    goal=f"goal-{rid}",
                    status="PENDING",
                    execution_mode="SINGLE",
                    trace_id=f"tr-{rid}",
                    created_at=t,
                    updated_at=t,
                )
            )
            s.flush()
            s.add(
                AgentCheckpoint(
                    id=f"cp-{rid}",
                    run_id=rid,
                    version=1,
                    node="created",
                    state_json={},
                    created_at=t,
                    updated_at=t,
                )
            )

        add("r-a1", conv_a, 0)
        add("r-a2", conv_a, 1)  # same conversation as r-a1 -> must wait!
        add("r-b1", conv_b, 2)  # different conversation -> must run in parallel!
        s.commit()

    settings = SimpleNamespace(
        agent_active_timeout_seconds=120,
        agent_token_encryption_key=_TEST_KEY,
    )
    w1 = RuntimeWorker(
        settings=settings,
        session_factory=db_session_factory,
        registry=SimpleNamespace(),
        java_client=SimpleNamespace(),
        model_gateway=SimpleNamespace(),
        worker_id="w1",
    )
    w2 = RuntimeWorker(
        settings=settings,
        session_factory=db_session_factory,
        registry=SimpleNamespace(),
        java_client=SimpleNamespace(),
        model_gateway=SimpleNamespace(),
        worker_id="w2",
    )
    w3 = RuntimeWorker(
        settings=settings,
        session_factory=db_session_factory,
        registry=SimpleNamespace(),
        java_client=SimpleNamespace(),
        model_gateway=SimpleNamespace(),
        worker_id="w3",
    )

    assert w1.claim_next_run() == "r-a1"
    # Second worker skips r-a2 (same conversation as RUNNING r-a1) and claims r-b1!
    assert w2.claim_next_run() == "r-b1"
    # Third worker finds nothing claimable because r-a2 must wait for r-a1!
    assert w3.claim_next_run() is None
