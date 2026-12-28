"""T25 multi-agent contracts: fixed expert roster, structured expert/review outputs."""
from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator


@dataclass(frozen=True)
class ExpertSpec:
    domain: str
    agent_name: str
    label: str
    skill_domain: str
    manifest_skill: str
    keywords: tuple[str, ...]


EXPERT_SPECS: dict[str, ExpertSpec] = {
    "product": ExpertSpec(
        domain="product",
        agent_name="product_expert",
        label="商品专家",
        skill_domain="PRODUCT",
        manifest_skill="product_ops",
        keywords=("商品", "listing", "合规", "文案", "上架", "改价"),
    ),
    "inventory": ExpertSpec(
        domain="inventory",
        agent_name="inventory_expert",
        label="库存专家",
        skill_domain="INVENTORY",
        manifest_skill="inventory_ops",
        keywords=("库存", "补货", "采购", "缺货"),
    ),
    "ads": ExpertSpec(
        domain="ads",
        agent_name="ads_expert",
        label="广告专家",
        skill_domain="ADS",
        manifest_skill="ads_ops",
        keywords=("广告", "投放", "ROAS", "活动"),
    ),
    "customer": ExpertSpec(
        domain="customer",
        agent_name="customer_expert",
        label="客服专家",
        skill_domain="SUPPORT",
        manifest_skill="customer_service",
        keywords=("客服", "工单", "客户", "投诉"),
    ),
    "order": ExpertSpec(
        domain="order",
        agent_name="order_expert",
        label="订单专家",
        skill_domain="ANOMALY",
        manifest_skill="anomaly_ops",
        keywords=("订单", "物流", "履约", "异常", "售后"),
    ),
    "marketing": ExpertSpec(
        domain="marketing",
        agent_name="marketing_expert",
        label="营销专家",
        skill_domain="MARKETING",
        manifest_skill="marketing_ops",
        keywords=("营销", "秒杀", "优惠券", "促销", "发券"),
    ),
}
DOMAIN_TO_AGENT = {spec.domain: spec.agent_name for spec in EXPERT_SPECS.values()}
AGENT_TO_SPEC = {spec.agent_name: spec for spec in EXPERT_SPECS.values()}

_SUPERVISOR_ALLOWLIST_HITL = frozenset({"APPROVAL", "CONFIRMATION"})
COMMON_READ_TOOLS: tuple[str, ...] = ("search_policy", "search_sop")


class ExpertResult(BaseModel):
    """Structured expert handoff schema (no free-form agent-to-agent chat)."""

    model_config = ConfigDict(extra="forbid")

    conclusion: str = Field(default="", max_length=4000)
    evidence_ids: list[str] = Field(default_factory=list)
    suggested_actions: list[Any] = Field(default_factory=list)
    risk_level: Literal["LOW", "MEDIUM", "HIGH"] = "MEDIUM"
    confidence: float = Field(default=0.0, ge=0.0, le=1.0)
    open_issues: list[str] = Field(default_factory=list)

    @field_validator("evidence_ids", "open_issues", mode="before")
    @classmethod
    def _coerce_str_list(cls, value: Any) -> list[str]:
        if value is None:
            return []
        if not isinstance(value, list):
            return [str(value)]
        return [str(item)[:300] for item in value if item is not None][:50]

    @field_validator("risk_level", mode="before")
    @classmethod
    def _normalize_risk(cls, value: Any) -> str:
        return str(value or "MEDIUM").strip().upper()

    @field_validator("confidence", mode="before")
    @classmethod
    def _normalize_confidence(cls, value: Any) -> float:
        try:
            return max(0.0, min(1.0, float(value)))
        except (TypeError, ValueError):
            return 0.0


class ReviewResult(BaseModel):
    model_config = ConfigDict(extra="forbid")

    approved: bool = False
    issues: list[str] = Field(default_factory=list)
    summary: str = Field(default="", max_length=2000)

    @field_validator("issues", mode="before")
    @classmethod
    def _coerce_issues(cls, value: Any) -> list[str]:
        if value is None:
            return []
        if not isinstance(value, list):
            return [str(value)]
        return [str(item)[:500] for item in value if item is not None][:50]


__all__ = [
    "AGENT_TO_SPEC",
    "COMMON_READ_TOOLS",
    "DOMAIN_TO_AGENT",
    "EXPERT_SPECS",
    "ExpertResult",
    "ExpertSpec",
    "ReviewResult",
    "_SUPERVISOR_ALLOWLIST_HITL",
]
