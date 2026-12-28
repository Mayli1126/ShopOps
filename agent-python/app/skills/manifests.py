"""Built-in Skill manifests (runtime convergence layer; specs/tools remain authoritative)."""
from __future__ import annotations

from typing import Any

from app.skills.contracts import SkillManifest
from app.tools.registry import load_tool_registry, tool_domain

CUSTOMER_SERVICE_TOOLS: tuple[str, ...] = (
    "get_support_ticket",
    "list_support_tickets",
    "get_order_detail",
    "get_logistics_status",
    "get_product",
    "list_products",
    "get_inventory",
    "search_policy",
    "search_sop",
    "draft_customer_reply",
    "send_customer_reply",
    "transfer_to_human",
    "propose_refund",
    "propose_compensation",
)


def _catalog() -> dict[str, Any]:
    return {tool.name: tool for tool in load_tool_registry().all_tools()}


def _tools_by_domain(domain: str) -> tuple[str, ...]:
    catalog = _catalog()
    return tuple(sorted(name for name in catalog if tool_domain(name) == domain))


def _hitl_policy(names: tuple[str, ...]) -> dict[str, str]:
    catalog = _catalog()
    policy: dict[str, str] = {}
    for name in names:
        tool = catalog.get(name)
        if tool is not None:
            policy[name] = tool.hitl_mode
    return policy


def _build_manifests() -> dict[str, SkillManifest]:
    catalog = _catalog()
    product_tools = _tools_by_domain("PRODUCT")
    inventory_tools = _tools_by_domain("INVENTORY")
    ads_tools = _tools_by_domain("ADS")
    anomaly_tools = tuple(
        sorted(
            set(_tools_by_domain("ANOMALY"))
            | {
                "get_order_detail",
                "get_logistics_status",
                "contact_customer",
                "mark_order_risk",
                "get_product",
                "search_policy",
                "propose_refund",
                "propose_compensation",
                "propose_purchase_order",
                "propose_inventory_adjustment",
            }
        )
    )
    marketing_tools = _tools_by_domain("MARKETING")
    all_tools = tuple(sorted(catalog))
    manifests = [
        SkillManifest(
            skill_id="customer_service",
            name="客服 Agent",
            domain="SUPPORT",
            allowed_tools=CUSTOMER_SERVICE_TOOLS,
            required_roles=("STORE_ADMIN", "OPS", "CS", "APPROVER"),
            hitl_policy=_hitl_policy(CUSTOMER_SERVICE_TOOLS),
            prompt_ref="customer-service-v1",
            limits={"max_tool_calls": 20, "max_reply_chars": 4000, "max_citations": 5},
        ),
        SkillManifest(
            skill_id="product_ops",
            name="商品运营 Agent",
            domain="PRODUCT",
            allowed_tools=product_tools,
            required_roles=("STORE_ADMIN", "OPS", "APPROVER"),
            hitl_policy=_hitl_policy(product_tools),
            prompt_ref="product-ops-v1",
            limits={"max_tool_calls": 30},
        ),
        SkillManifest(
            skill_id="inventory_ops",
            name="库存运营 Agent",
            domain="INVENTORY",
            allowed_tools=inventory_tools,
            required_roles=("STORE_ADMIN", "OPS", "APPROVER"),
            hitl_policy=_hitl_policy(inventory_tools),
            prompt_ref="inventory-ops-v1",
            limits={"max_tool_calls": 30},
        ),
        SkillManifest(
            skill_id="ads_ops",
            name="广告运营 Agent",
            domain="ADS",
            allowed_tools=ads_tools,
            required_roles=("STORE_ADMIN", "OPS", "APPROVER"),
            hitl_policy=_hitl_policy(ads_tools),
            prompt_ref="ads-ops-v1",
            limits={"max_tool_calls": 30},
        ),
        SkillManifest(
            skill_id="anomaly_ops",
            name="异常运营 Agent",
            domain="ANOMALY",
            allowed_tools=anomaly_tools,
            required_roles=("STORE_ADMIN", "OPS", "APPROVER"),
            hitl_policy=_hitl_policy(anomaly_tools),
            prompt_ref="anomaly-ops-v1",
            limits={"max_tool_calls": 30},
        ),
        SkillManifest(
            skill_id="marketing_ops",
            name="营销运营 Agent",
            domain="MARKETING",
            allowed_tools=marketing_tools,
            required_roles=("STORE_ADMIN", "OPS", "APPROVER"),
            hitl_policy=_hitl_policy(marketing_tools),
            prompt_ref="marketing-ops-v1",
            limits={"max_tool_calls": 30},
        ),
        SkillManifest(
            skill_id="ops_general",
            name="通用运营 Agent",
            domain="GENERAL",
            allowed_tools=all_tools,
            required_roles=("STORE_ADMIN", "OPS", "CS", "APPROVER"),
            hitl_policy=_hitl_policy(all_tools),
            prompt_ref="ops-general-v1",
            limits={"max_tool_calls": 40},
        ),
    ]
    return {manifest.skill_id: manifest for manifest in manifests}


BUILTIN_SKILL_MANIFESTS: dict[str, SkillManifest] = _build_manifests()
SKILL_MANIFESTS = BUILTIN_SKILL_MANIFESTS

__all__ = ["BUILTIN_SKILL_MANIFESTS", "CUSTOMER_SERVICE_TOOLS", "SKILL_MANIFESTS"]
