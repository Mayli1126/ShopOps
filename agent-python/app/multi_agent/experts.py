"""T25 read-only domain experts: Skill whitelist resolution and deterministic read plans."""
from __future__ import annotations

from typing import Any

from app.intent.entities import extract_entities
from app.multi_agent.actions import extract_goal_actions
from app.multi_agent.contracts import COMMON_READ_TOOLS, ExpertResult, ExpertSpec
from app.skills.resolver import SkillResolver
from app.tools.registry import ToolRegistry
from app.workflows.domain_base import (
    extract_int,
    extract_json_payload,
    extract_labeled_text,
    extract_labeled_uuid,
    extract_list,
    extract_time_range,
    kv_text,
    pick,
    recursive_get,
)


def resolve_expert_scope(
    *,
    resolver: SkillResolver,
    registry: ToolRegistry,
    roles: list[str],
    spec: ExpertSpec,
) -> dict[str, Any]:
    """Resolve domain Skill via SkillResolver, then hard-filter to read/compute tools only."""
    primary = resolver.resolve(roles, domain=spec.skill_domain, agent_name=spec.manifest_skill)
    common = resolver.resolve(
        roles,
        domain="GENERAL",
        mcp_scope={"tools": list(COMMON_READ_TOOLS)},
    )
    allowed: list[str] = []
    injected: list[str] = list(primary.injected_skills)
    if common.injected_skills and not injected:
        injected.extend(common.injected_skills)
    for name in list(primary.allowed_tools) + list(common.allowed_tools):
        tool = registry.get(name)
        if tool is None:
            continue
        if tool.access_type not in {"read", "compute"}:
            continue
        if tool.hitl_mode != "NONE":
            continue
        if name not in allowed:
            allowed.append(name)
    return {
        "injected_skills": injected,
        "allowed_tools": allowed,
        "hitl_policy": {name: "NONE" for name in allowed},
        "prompt_refs": list(primary.prompt_refs),
        "limits": dict(primary.limits),
    }


def _ids(goal: str, payload: dict[str, Any]) -> dict[str, Any]:
    entities = extract_entities(goal)
    for key in (
        "product_id", "sku_id", "campaign_id", "activity_id", "coupon_id", "order_id",
        "anomaly_id", "batch_id", "finding_id", "ticket_id",
    ):
        if isinstance(payload.get(key), str) and payload[key]:
            entities[key] = payload[key]
    return entities


def _policy_keywords(goal: str) -> bool:
    return any(word in goal.lower() for word in ("sop", "政策", "规则", "规范", "操作指引", "赔付标准", "制度"))


def _sop_vs_policy(goal: str) -> tuple[str, str]:
    lowered = goal.lower()
    if "sop" in lowered or any(word in goal for word in ("流程", "规范", "操作指引")):
        return "search_sop", "SOP"
    return "search_policy", "POLICY"


def plan_expert_tools(
    *,
    spec: ExpertSpec,
    goal: str,
    allowed_tools: list[str],
    registry: ToolRegistry,
) -> list[tuple[str, dict[str, Any]]]:
    payload = extract_json_payload(goal) or {}
    entities = _ids(goal, payload)
    allowed = set(allowed_tools)
    plan: list[tuple[str, dict[str, Any]]] = []
    seen: set[str] = set()

    def add(tool_name: str, args: dict[str, Any]) -> None:
        if tool_name in allowed and tool_name not in seen and registry.get(tool_name) is not None:
            seen.add(tool_name)
            plan.append((tool_name, args))

    domain = spec.domain
    if domain == "product":
        product_id = str(entities.get("product_id") or "")
        if product_id:
            add("get_product", {"product_id": product_id})
            if any(word in goal for word in ("合规", "检查", "compliance")):
                version = payload.get("version_no") if isinstance(payload.get("version_no"), int) else extract_int(
                    goal, (r"version_no", r"版本号")
                )
                args = {"product_id": product_id}
                if version is not None:
                    args["version_no"] = version
                add("check_product_compliance", args)
            if any(word in goal.lower() for word in ("listing", "文案", "标题", "优化", "建议")):
                args = {"product_id": product_id}
                if isinstance(payload.get("style"), str):
                    args["style"] = payload["style"]
                else:
                    style = extract_labeled_text(goal, (r"风格", r"style"))
                    if style:
                        args["style"] = style
                add("generate_listing", args)
        else:
            add("list_products", {})
    elif domain == "inventory":
        sku_id = str(entities.get("sku_id") or "")
        if sku_id:
            add("get_inventory", {"sku_id": sku_id})
            if any(word in goal for word in ("趋势", "销量", "销售", "分析")):
                args = {"sku_id": sku_id}
                days = extract_int(goal, (r"days", r"天数"))
                if days is not None:
                    args["days"] = days
                add("get_sales_trend", args)
            if any(word in goal for word in ("预测", "补货", "建议", "分析", "库存")):
                add("get_inventory_forecast", {"sku_id": sku_id})
        else:
            add("list_low_stock_products", {})
            if any(word in goal for word in ("采购", "采购单")):
                add("list_purchase_orders", {})
    elif domain == "ads":
        campaign_id = str(entities.get("campaign_id") or "")
        batch_id = str(entities.get("batch_id") or "")
        start, end = extract_time_range(goal)
        lowered = goal.lower()
        if campaign_id and any(word in goal for word in ("异常", "解释", "诊断")) and not (start and end):
            add("explain_ad_anomaly", {"campaign_id": campaign_id})
        if start and end:
            args = {"from": start, "to": end}
            if campaign_id:
                args["campaign_id"] = campaign_id
            if isinstance(payload.get("metrics"), list):
                args["metrics"] = payload["metrics"]
            add("query_ad_performance", args)
        if any(word in lowered for word in ("低roas", "低 roas", "低效", "roas")) or not plan:
            low_args: dict[str, Any] = {}
            if start and end:
                low_args["from"], low_args["to"] = start, end
            target = payload.get("target_roas")
            if isinstance(target, (int, float)):
                low_args["target_roas"] = float(target)
            add("find_low_roas_campaigns", low_args)
        if campaign_id and "explain_ad_anomaly" not in seen:
            add("explain_ad_anomaly", {"campaign_id": campaign_id})
        if batch_id:
            add("get_ad_import_status", {"batch_id": batch_id})
    elif domain == "customer":
        ticket_id = str(entities.get("ticket_id") or "")
        order_id = str(entities.get("order_id") or "")
        if ticket_id:
            add("get_support_ticket", {"ticket_id": ticket_id})
        else:
            add("list_support_tickets", {})
        if order_id:
            add("get_order_detail", {"order_id": order_id})
            if any(word in goal for word in ("物流", "快递", "发货", "履约")):
                add("get_logistics_status", {"order_id": order_id})
        if _policy_keywords(goal) or any(word in goal for word in ("退款", "投诉", "售后")):
            tool_name, _ = _sop_vs_policy(goal)
            if tool_name == "search_sop" and "search_sop" not in allowed:
                tool_name = "search_policy"
            add(tool_name, {"query": goal[:500], "top_k": 5})
    elif domain == "order":
        order_id = str(entities.get("order_id") or "")
        anomaly_id = str(entities.get("anomaly_id") or "")
        if order_id:
            add("get_order_detail", {"order_id": order_id})
            if any(word in goal for word in ("物流", "快递", "发货", "履约", "异常", "延迟")):
                add("get_logistics_status", {"order_id": order_id})
        if anomaly_id:
            add("get_anomaly_context", {"anomaly_id": anomaly_id})
        if not order_id and not anomaly_id:
            add("list_anomaly_tickets", {})
        if _policy_keywords(goal):
            tool_name, _ = _sop_vs_policy(goal)
            add(tool_name, {"query": goal[:500], "top_k": 5})
    elif domain == "marketing":
        activity_id = str(entities.get("activity_id") or "")
        coupon_id = str(entities.get("coupon_id") or "")
        if activity_id:
            add("get_flash_sale_performance", {"activity_id": activity_id})
            if any(word in goal for word in ("风险", "检查", "评估")):
                add("check_promotion_risk", {"activity_id": activity_id})
        if coupon_id:
            add("analyze_coupon_performance", {"coupon_id": coupon_id})
            if any(word in goal for word in ("风险", "检查", "评估")):
                add("check_promotion_risk", {"coupon_id": coupon_id})
        if not activity_id and not coupon_id:
            add("list_flash_sale_candidates", {})
            if any(word in goal for word in ("风险", "检查", "评估", "促销", "营销")):
                risk_args: dict[str, Any] = {}
                sku_id = str(entities.get("sku_id") or "")
                if sku_id:
                    risk_args["sku_id"] = sku_id
                add("check_promotion_risk", risk_args)
    if _policy_keywords(goal):
        tool_name, _ = _sop_vs_policy(goal)
        add(tool_name, {"query": goal[:500], "top_k": 5})
    return plan


def _data_preview(data: Any) -> dict[str, Any]:
    if not isinstance(data, dict):
        return {}
    preview: dict[str, Any] = {}
    keys = (
        "status", "title", "product_id", "sku_id", "available", "on_hand", "reserved", "locked",
        "total_sales", "days", "impressions", "clicks", "spend_cents", "revenue_cents", "roas",
        "conversions", "ctr", "cpc", "cvr", "risk_level", "risks", "evidence", "order_id",
        "anomaly_type", "confidence", "logistics_status", "tracking_no", "carrier",
        "available_stock", "stock", "quantity", "items", "citations",
    )
    for key in keys:
        value = recursive_get(data, (key,), default=None)
        if value is not None and key not in {"items", "citations"}:
            preview[key] = value if isinstance(value, (int, float, str, bool)) else str(value)[:200]
    items = extract_list(data, ("items", "suggestions", "rows", "campaigns", "orders", "tickets"))
    if items:
        preview["item_count"] = len(items)
    return preview


def build_fallback_expert_result(
    *,
    spec: ExpertSpec,
    goal: str,
    allowed_tools: list[str],
    tool_outcomes: list[dict[str, Any]],
    suggested_actions: list[dict[str, Any]],
) -> dict[str, Any]:
    succeeded = [item for item in tool_outcomes if item.get("status") == "OK"]
    failed = [item for item in tool_outcomes if item.get("status") != "OK"]
    evidence_ids: list[str] = []
    previews: list[str] = []
    for item in succeeded:
        evidence_id = str(item.get("evidence_id") or "")
        if evidence_id:
            evidence_ids.append(evidence_id)
        for citation_id in item.get("citation_ids") or []:
            if isinstance(citation_id, str) and citation_id and citation_id not in evidence_ids:
                evidence_ids.append(citation_id)
        preview = _data_preview(item.get("data"))
        if preview:
            previews.append(f"{item.get('tool_name')}：" + kv_text(list(preview.items())))
        else:
            previews.append(f"{item.get('tool_name')}：工具返回成功但字段有限")
    open_issues: list[str] = []
    for item in failed:
        code = item.get("error_code") or item.get("status") or "TOOL_FAILED"
        open_issues.append(f"{item.get('tool_name')}调用失败（{code}）")
    if not allowed_tools:
        open_issues.append("当前角色无该领域可用只读工具权限")
    if not succeeded:
        conclusion = "未获得可用工具证据，无法形成确定性结论。"
        confidence = 0.2
        risk_level = "MEDIUM"
    else:
        conclusion = f"{spec.label}基于只读工具证据分析：" + "；".join(previews[:6])
        confidence = 0.8 if not failed else 0.55
        high_risk = any(
            word in goal for word in ("异常", "缺货", "退款", "赔付", "高风险", "投诉", "金额不一致")
        ) or spec.domain in {"order"}
        risk_level = "HIGH" if high_risk else "MEDIUM"
    result = ExpertResult(
        conclusion=conclusion[:4000],
        evidence_ids=evidence_ids[:50],
        suggested_actions=suggested_actions,
        risk_level=risk_level,
        confidence=confidence,
        open_issues=open_issues,
    )
    return result.model_dump()


def domain_goal_actions(goal: str, registry: ToolRegistry, domain: str) -> list[dict[str, Any]]:
    return [action for action in extract_goal_actions(goal, registry) if action.get("domain") == domain]


__all__ = [
    "build_fallback_expert_result",
    "domain_goal_actions",
    "plan_expert_tools",
    "resolve_expert_scope",
]
