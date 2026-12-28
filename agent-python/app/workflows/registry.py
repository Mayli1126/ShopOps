"""Workflow registry and goal routing for T24 business workflows."""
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

_EXPLICIT_DOMAIN_MARKERS = (
    "商品工作流",
    "商品运营",
    "商品任务",
    "库存工作流",
    "库存运营",
    "库存任务",
    "广告工作流",
    "广告运营",
    "广告任务",
    "异常工作流",
    "异常运营",
    "异常任务",
    "营销工作流",
    "营销运营",
    "营销任务",
)


def _is_customer_like(text: str, lowered: str) -> bool:
    return any(keyword in lowered for keyword in ("客服", "ticket", "customer service", "support ticket")) or (
        "工单" in text and not any(marker in text for marker in _EXPLICIT_DOMAIN_MARKERS)
    )


def is_mcp_goal(goal: str, state: dict[str, Any] | None = None) -> bool:
    return bool(state and state.get("workflow") == "mcp")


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


def is_product_goal(goal: str, state: dict[str, Any] | None = None) -> bool:
    if state and state.get("workflow") == "product_ops":
        return True
    text = str(goal or "")
    lowered = text.lower()
    if _is_customer_like(text, lowered) and not any(
        marker in text for marker in ("商品工作流", "商品运营", "商品任务")
    ):
        return False
    explicit = (
        "商品工作流",
        "商品运营",
        "商品任务",
        "发布商品",
        "商品发布",
        "上架商品",
        "商品上架",
        "下架商品",
        "商品下架",
        "商品改价",
        "商品调价",
        "商品回滚",
        "回滚商品",
        "商品草稿",
        "创建商品",
        "新建商品",
        "更新商品",
        "商品合规",
        "商品价格",
        "修改价格",
        "调整价格",
        "商品详情",
        "查询商品",
        "listing 文案",
        "listing文案",
        "product workflow",
        "product_ops",
        "publish product",
        "create product",
        "update product",
        "product listing",
        "product compliance",
        "price change",
    )
    if any(keyword in lowered for keyword in explicit):
        return True
    if _UUID_RE.search(text) and re.search(
        r"(?:商品|产品)", text
    ) and re.search(r"(?:发布|上架|下架|改价|调价|价格|回滚|草稿|合规|listing|编辑|更新|create|publish)", lowered):
        return True
    return False


def is_inventory_goal(goal: str, state: dict[str, Any] | None = None) -> bool:
    if state and state.get("workflow") == "inventory_ops":
        return True
    text = str(goal or "")
    lowered = text.lower()
    if _is_customer_like(text, lowered) and not any(
        marker in text for marker in ("库存工作流", "库存运营", "库存任务")
    ):
        return False
    explicit = (
        "库存工作流",
        "库存运营",
        "库存任务",
        "库存管理",
        "库存查询",
        "库存盘点",
        "库存调整",
        "调整库存",
        "库存修正",
        "盘点修正",
        "采购工作流",
        "采购建议",
        "补货建议",
        "补货分析",
        "补货工作流",
        "低库存分析",
        "库存预警",
        "库存预测",
        "销量趋势",
        "销售趋势",
        "采购单",
        "提交采购",
        "创建采购",
        "采购提案",
        "采购计划",
        "补货计划",
        "查询库存",
        "查询采购单",
        "查询低库存",
        "inventory workflow",
        "inventory_ops",
        "low stock",
        "purchase order",
        "inventory adjustment",
        "stock adjustment",
        "sales trend",
        "inventory forecast",
    )
    if any(keyword in lowered for keyword in explicit):
        return True
    if "补货" in text and (_UUID_RE.search(text) or "sku" in lowered) and not any(
        word in text for word in ("建议", "分析", "预测")
    ):
        return True
    if re.search(r"(?:库存|采购).{0,24}(?:工作流|运营|任务|调整|预警|预测|趋势|分析|清单|查询)", text):
        return True
    return False


def is_ads_goal(goal: str, state: dict[str, Any] | None = None) -> bool:
    if state and state.get("workflow") == "ads_ops":
        return True
    text = str(goal or "")
    lowered = text.lower()
    if _is_customer_like(text, lowered) and not any(
        marker in text for marker in ("广告工作流", "广告运营", "广告任务")
    ):
        return False
    explicit = (
        "广告工作流",
        "广告运营",
        "广告任务",
        "广告分析",
        "广告诊断",
        "广告表现",
        "广告数据",
        "广告异常",
        "广告预算",
        "广告导入",
        "导入广告",
        "广告活动",
        "广告效果",
        "投放效果",
        "广告花费",
        "ads workflow",
        "ads_ops",
        "ad performance",
        "low roas",
        "ad anomaly",
        "ad campaign",
        "import ads",
        "暂停广告",
        "恢复广告",
        "广告投放",
        "低roas",
        "低 roas",
        "roas",
    )
    if any(keyword in lowered for keyword in explicit):
        return True
    if "广告" in text and re.search(r"(?:工作流|运营|任务|分析|诊断|表现|预算|导入|暂停|恢复|活动|异常|调整)", text):
        return True
    return False


def is_anomaly_goal(goal: str, state: dict[str, Any] | None = None) -> bool:
    if state and state.get("workflow") == "anomaly_ops":
        return True
    text = str(goal or "")
    lowered = text.lower()
    if _is_customer_like(text, lowered) and not any(
        marker in text for marker in ("异常工作流", "异常运营", "异常任务")
    ):
        return False
    explicit = (
        "异常工作流",
        "异常运营",
        "异常任务",
        "异常工单",
        "异常处理",
        "异常扫描",
        "异常分析",
        "异常诊断",
        "订单异常",
        "异常订单",
        "处理异常",
        "anomaly workflow",
        "anomaly_ops",
        "order anomaly",
        "anomaly ticket",
        "close anomaly",
        "scan anomalies",
        "关闭异常",
        "anomaly",
    )
    if any(keyword in lowered for keyword in explicit):
        return True
    if "异常" in text and re.search(r"(?:扫描|工单|上下文|处理|方案|补发|加急|风险|关闭|验证|SOP|政策)", text):
        return True
    return False


def is_marketing_goal(goal: str, state: dict[str, Any] | None = None) -> bool:
    if state and state.get("workflow") == "marketing_ops":
        return True
    text = str(goal or "")
    lowered = text.lower()
    if _is_customer_like(text, lowered) and not any(
        marker in text for marker in ("营销工作流", "营销运营", "营销任务")
    ):
        return False
    explicit = (
        "营销工作流",
        "营销运营",
        "营销任务",
        "秒杀活动",
        "秒杀",
        "优惠券",
        "发券",
        "活动发布",
        "促销活动",
        "营销活动",
        "促销风险",
        "活动风险",
        "营销计划",
        "marketing workflow",
        "marketing_ops",
        "flash sale",
        "flash-sale",
        "promotion risk",
        "券活动",
        "flash sale",
        "coupon",
    )
    if any(keyword in lowered for keyword in explicit):
        return True
    if re.search(r"(?:创建|发布|暂停|恢复|结束|增加|分析|查询|检查).{0,24}(?:秒杀|优惠券|营销|促销)", text):
        return True
    return False


WorkflowDetector = Callable[[str, dict[str, Any]], bool]
WorkflowHandler = Callable[..., Any]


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
        active = (state or {}).get("workflow")
        if isinstance(active, str) and active:
            if active == "mcp":
                return WorkflowEntry(name="mcp", detector=is_mcp_goal, handler=None)
            for entry in self._entries:
                if entry.name == active:
                    return entry
        for entry in self._entries:
            if entry.detector(str(goal or ""), state or {}):
                return entry
        return None

    def names(self) -> list[str]:
        return [entry.name for entry in self._entries]


def create_default_workflow_registry() -> WorkflowRegistry:
    registry = WorkflowRegistry()
    # Domain-specific workflows are checked before the broader customer detector.
    registry.register("product_ops", is_product_goal, handler=None)
    registry.register("inventory_ops", is_inventory_goal, handler=None)
    registry.register("ads_ops", is_ads_goal, handler=None)
    registry.register("anomaly_ops", is_anomaly_goal, handler=None)
    registry.register("marketing_ops", is_marketing_goal, handler=None)
    registry.register("customer_service", is_customer_service_goal, handler=None)
    return registry


__all__ = [
    "WorkflowEntry",
    "WorkflowRegistry",
    "create_default_workflow_registry",
    "is_ads_goal",
    "is_anomaly_goal",
    "is_customer_service_goal",
    "is_inventory_goal",
    "is_marketing_goal",
    "is_mcp_goal",
    "is_product_goal",
]
