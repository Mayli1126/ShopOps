"""Intent recognition contracts for customer service (PRD 9 intents, §5.8)."""
from __future__ import annotations

from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field

INTENT_NAMES: tuple[str, ...] = (
    "ORDER_STATUS",
    "LOGISTICS",
    "PRODUCT_INFO",
    "INVENTORY",
    "REFUND_RETURN",
    "MODIFY_ADDRESS",
    "COMPLAINT",
    "URGENT",
    "HUMAN",
)
INTENTS = INTENT_NAMES
IntentName = Literal[
    "ORDER_STATUS",
    "LOGISTICS",
    "PRODUCT_INFO",
    "INVENTORY",
    "REFUND_RETURN",
    "MODIFY_ADDRESS",
    "COMPLAINT",
    "URGENT",
    "HUMAN",
]
RoutingDecision = Literal["ROUTE", "CLARIFY", "HANDOFF"]

INTENT_LABELS: dict[str, str] = {
    "ORDER_STATUS": "订单状态",
    "LOGISTICS": "物流查询",
    "PRODUCT_INFO": "商品咨询",
    "INVENTORY": "库存咨询",
    "REFUND_RETURN": "退款退货",
    "MODIFY_ADDRESS": "修改地址",
    "COMPLAINT": "投诉建议",
    "URGENT": "催单加急",
    "HUMAN": "转人工",
}


class IntentCandidate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    intent: IntentName
    confidence: float = Field(ge=0.0, le=1.0)
    entities: dict[str, Any] = Field(default_factory=dict)


class IntentRecognitionResult(BaseModel):
    model_config = ConfigDict(extra="forbid")

    primary_intent: IntentName | None = None
    secondary_intents: list[IntentName] = Field(default_factory=list)
    intents: list[IntentCandidate] = Field(default_factory=list)
    entities: dict[str, Any] = Field(default_factory=dict)
    confidence: float = Field(default=0.0, ge=0.0, le=1.0)
    routing: RoutingDecision = "HANDOFF"
    clarification: str | None = None
    reason: str = ""
    method: Literal["RULE", "VECTOR", "FUSION", "LLM", "FUSION_FALLBACK"] = "FUSION"
    rule_scores: dict[str, float] = Field(default_factory=dict)
    vector_scores: dict[str, float] = Field(default_factory=dict)
    llm_called: bool = False
    llm_error: str | None = None
    model_metadata: Any | None = Field(default=None, exclude=True)

    def to_state_dict(self) -> dict[str, Any]:
        return self.model_dump(mode="json", exclude={"model_metadata"})

    @property
    def intent(self) -> str | None:
        return self.primary_intent

    @property
    def primary(self) -> str | None:
        return self.primary_intent

    @property
    def secondary(self) -> list[str]:
        return list(self.secondary_intents)


def build_clarification(result: IntentRecognitionResult) -> str:
    candidates = [item.intent for item in result.intents[:3]]
    if len(candidates) >= 2:
        labels = "、".join(INTENT_LABELS.get(name, name) for name in candidates)
        return f"为了准确帮您处理，请确认您想咨询的是：{labels}？请补充具体信息。"
    if candidates:
        label = INTENT_LABELS.get(candidates[0], candidates[0])
        return f"为了更好地帮您处理{label}问题，请补充订单号/商品或具体描述。"
    return "请补充更具体的订单号、商品或问题描述，以便进一步为您处理。"
