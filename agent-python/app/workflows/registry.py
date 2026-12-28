"""Workflow registry and goal routing for T24 (customer_service first; general fallback)."""
from __future__ import annotations

import re
from collections.abc import Callable
from dataclasses import dataclass
from typing import Any

_UUID_RE = re.compile(r"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

_CUSTOMER_KEYWORDS = (
    "客服",
    "工单",
    "ticket",
    "customer service",
    "support ticket",
    "客户咨询",
    "客户消息",
    "客户问题",
    "回复客户",
    "处理工单",
)
_CUSTOMER_INTENT_HINTS = (
    "投诉",
    "催单",
    "转人工",
    "改地址",
    "修改地址",
    "收货地址",
    "物流",
    "快递",
    "退款",
    "退货",
    "售后",
    "订单状态",
    "商品咨询",
    "库存咨询",
    "客户",
)

WorkflowDetector = Callable[[str, dict[str, Any]], bool]
WorkflowHandler = Callable[..., Any]


def is_customer_service_goal(goal: str, state: dict[str, Any] | None = None) -> bool:
    if state and state.get("workflow") == "customer_service":
        return True
    text = str(goal or "")
    lowered = text.lower()
    if any(keyword in lowered for keyword in _CUSTOMER_KEYWORDS):
        return True
    if _UUID_RE.search(text) and any(hint in text for hint in _CUSTOMER_INTENT_HINTS):
        return True
    return False


@dataclass(frozen=True)
class WorkflowEntry:
    name: str
    detector: WorkflowDetector
    handler: WorkflowHandler | None = None


class WorkflowRegistry:
    def __init__(self) -> None:
        self._entries: list[WorkflowEntry] = []

    def register(
        self,
        name: str,
        detector: WorkflowDetector,
        handler: WorkflowHandler | None = None,
    ) -> None:
        self._entries = [entry for entry in self._entries if entry.name != name]
        self._entries.append(WorkflowEntry(name=name, detector=detector, handler=handler))

    def match(self, goal: str, state: dict[str, Any] | None = None) -> WorkflowEntry | None:
        for entry in self._entries:
            if entry.detector(str(goal or ""), state or {}):
                return entry
        return None

    def names(self) -> list[str]:
        return [entry.name for entry in self._entries]


def create_default_workflow_registry() -> WorkflowRegistry:
    registry = WorkflowRegistry()
    registry.register("customer_service", is_customer_service_goal, handler=None)
    return registry


__all__ = [
    "WorkflowEntry",
    "WorkflowRegistry",
    "create_default_workflow_registry",
    "is_customer_service_goal",
]
