"""Tests for multi-turn conversation_id context memory (ContextManager + worker)."""
from __future__ import annotations

from datetime import datetime, timedelta, timezone
from unittest.mock import MagicMock

from app.context.context_manager import ContextManager
from app.models.entities import AgentCheckpoint, AgentRun
from app.runtime.worker import RuntimeWorker


def test_context_manager_injects_bounded_conversation_history_before_current_goal():
    cm = ContextManager()
    history = []
    for i in range(10):
        history.append({"role": "user", "content": f"问题-{i}-" + ("x" * 1000)})
        history.append({"role": "assistant", "content": f"回答-{i}-" + ("y" * 1500)})

    messages = cm.build_messages(
        goal="把刚才第二个商品补货 50 件",
        state={},
        memories=["偏好：安全库存 14 天"],
        conversation_history=history,
    )

    assert messages[0].role == "system"
    assert "偏好：安全库存 14 天" in messages[0].content
    # system + 6 turns (12 messages) + current user goal = 14
    assert len(messages) == 14
    assert messages[1].role == "user"
    assert messages[1].content.startswith("问题-4-")
    assert messages[1].content.endswith("…[已截断]")
    assert messages[-2].role == "assistant"
    assert messages[-2].content.startswith("回答-9-")
    assert messages[-2].content.endswith("…[已截断]")
    assert messages[-1].role == "user"
    assert messages[-1].content == "把刚才第二个商品补货 50 件"


def test_worker_loads_only_same_store_and_conversation_parent_runs(db_session_factory):
    base = datetime(2026, 12, 30, 10, 0, 0, tzinfo=timezone.utc)
    store_a = "00000000-0000-7000-8000-000000000001"
    store_b = "00000000-0000-7000-8000-000000000002"
    conv_1 = "00000000-0000-7000-8000-0000000000c1"
    conv_2 = "00000000-0000-7000-8000-0000000000c2"

    with db_session_factory() as db_session:
        def add_run(rid, store_id, conv_id, goal, content, offset_s, parent_run_id=None):
            run = AgentRun(
                id=rid,
                store_id=store_id,
                user_id="u-1",
                conversation_id=conv_id,
                goal=goal,
                status="SUCCEEDED",
                execution_mode="SINGLE",
                trace_id=f"tr-{rid}",
                parent_run_id=parent_run_id,
                created_at=base + timedelta(seconds=offset_s),
                updated_at=base + timedelta(seconds=offset_s),
            )
            db_session.add(run)
            db_session.flush()
            db_session.add(
                AgentCheckpoint(
                    id=f"cp-{rid}",
                    run_id=rid,
                    version=1,
                    node="completed",
                    state_json={"result_summary": {"content": content}},
                    created_at=base + timedelta(seconds=offset_s),
                    updated_at=base + timedelta(seconds=offset_s),
                )
            )
            return run

        # Included: same store + same conversation + parent is None + earlier than current
        add_run("r-1", store_a, conv_1, "看看低库存SKU", "发现 SKU-001 仅剩 3 件", 0)
        # Excluded: child expert run
        add_run("r-child", store_a, conv_1, "子任务", "不应混入", 10, parent_run_id="r-1")
        # Excluded: different store (even with same conversation_id)
        add_run("r-other-store", store_b, conv_1, "别的店铺问题", "绝不能泄漏", 15)
        # Excluded: different conversation
        add_run("r-other-conv", store_a, conv_2, "别的会话", "不应混入", 20)
        # Current run
        current = add_run("r-curr", store_a, conv_1, "把刚才那个补货50件", "", 30)
        db_session.commit()

        worker = object.__new__(RuntimeWorker)
        worker.settings = MagicMock()
        turns = worker._load_conversation_history(db_session, current, limit_runs=6)

        assert turns == [
            {"role": "user", "content": "看看低库存SKU"},
            {"role": "assistant", "content": "发现 SKU-001 仅剩 3 件"},
        ]
