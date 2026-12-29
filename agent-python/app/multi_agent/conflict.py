"""Deterministic T25 conflict detection and priority resolution.

Priority (highest -> lowest): tool business facts > safety/policy >
inventory/fulfillment/funds risk > growth suggestions.
Unresolvable conflicts (e.g. conflicting tool facts of equal rank) return
``unresolved=True`` so the supervisor hands off to MANUAL.
"""
from __future__ import annotations

import json
import re
from typing import Any

PRIORITY_ORDER: tuple[str, ...] = ("tool_fact", "safety_policy", "risk", "growth")
PRIORITY_RANK: dict[str, int] = {name: index + 1 for index, name in enumerate(PRIORITY_ORDER)}

_GROWTH_TOOLS = frozenset(
    {
        "propose_product_publish",
        "propose_product_price_change",
        "propose_flash_sale_publish",
        "propose_flash_sale_stock_increase",
        "propose_coupon_publish",
        "propose_coupon_quantity_increase",
        "propose_campaign_budget_change",
        "resume_campaign",
        "resume_ad_campaign",
        "resume_flash_sale",
        "resume_coupon",
    }
)
_NEGATIVE_FACT_WORDS = (
    "缺货", "无库存", "库存不足", "库存为0", "库存为 0", "不可用", "停售", "下架",
    "合规不通过", "未通过", "失败", "异常", "高风险", "不可发布", "不允许",
)
_POLICY_WORDS = ("政策", "规则", "合规", "安全", "禁止", "审批", "违规")
_UUID_RE = re.compile(r"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")


def _mentions_foreign_entity(conclusion: str, target_ids: set[str]) -> bool:
    """True when conclusion names business entity UUID(s) that do not include the goal target."""

    if not target_ids:
        return False
    mentioned = {item.lower() for item in _UUID_RE.findall(str(conclusion or ""))}
    return bool(mentioned) and not (mentioned & target_ids)


def _has_policy_word(text: str) -> bool:
    value = str(text or "")
    return any(word in value for word in _POLICY_WORDS) or bool(
        re.search(r"(?:policy|compliance)", value, re.I)
    )


def _stock_claim_candidate_context(source: str, start: int, end: int) -> bool:
    """Ignore stock numbers describing candidate/other products rather than the target entity."""

    window = source[max(0, start - 80):min(len(source), end + 20)]
    return any(marker in window for marker in ("候选", "其中包含", "其他商品", "示例商品", "列表中"))


def _claim_stock(text: str) -> int | None:
    """Extract the actual available/on-hand stock claim, ignoring safety/target/activity/candidate stock."""

    source = str(text or "")
    primary = re.search(
        r"(?:可用库存|可售库存|现有库存|当前库存|库存数量|(?<![A-Za-z_])on_hand|(?<![A-Za-z_])available(?:_stock)?)"
        r"\s*(?:为|是|[:：=])?\s*(\d+)",
        source,
        re.I,
    )
    if primary and not _stock_claim_candidate_context(source, primary.start(), primary.end()):
        try:
            return int(primary.group(1))
        except ValueError:
            return None
    for match in re.finditer(
        r"(?<![安全目标活动锁定预留])(?:库存)\s*(?:为|是|[:：=])?\s*(\d+)",
        source,
    ):
        start = match.start()
        prefix = source[max(0, start - 2):start]
        if prefix in {"安全", "目标", "活动", "锁定", "预留"}:
            continue
        if _stock_claim_candidate_context(source, match.start(), match.end()):
            continue
        try:
            return int(match.group(1))
        except ValueError:
            return None
    for match in re.finditer(
        r"(?<![A-Za-z_])stock\s*(?:为|是|[:：=])?\s*(\d+)",
        source,
        re.I,
    ):
        if _stock_claim_candidate_context(source, match.start(), match.end()):
            continue
        try:
            return int(match.group(1))
        except ValueError:
            return None
    return None


def _action_key(action: Any) -> str:
    if isinstance(action, dict):
        tool = str(action.get("tool_name") or action.get("action_type") or "")
        args = action.get("args") if isinstance(action.get("args"), dict) else {}
        canonical = json.dumps(args, ensure_ascii=False, sort_keys=True, separators=(",", ":"), default=str)
        return f"{tool}:{canonical}"
    return str(action)


def _action_tool(action: Any) -> str:
    if isinstance(action, dict):
        return str(action.get("tool_name") or action.get("action_type") or "")
    return str(action or "")


def resolve_conflicts(
    expert_results: dict[str, dict[str, Any]],
    review: dict[str, Any] | None,
    evidence_records: list[dict[str, Any]],
    *,
    goal: str = "",
) -> dict[str, Any]:
    review = review if isinstance(review, dict) else {}
    conflicts: list[dict[str, Any]] = []
    blocked_actions: set[str] = set()
    unresolved = False
    target_ids = {item.lower() for item in _UUID_RE.findall(str(goal or ""))}

    # 1) Conflicting tool facts of the same rank cannot be resolved by priority.
    stock_claims: list[tuple[str, int, list[str]]] = []
    for agent_name, result in expert_results.items():
        if not isinstance(result, dict):
            continue
        evidence_ids = result.get("evidence_ids") if isinstance(result.get("evidence_ids"), list) else []
        conclusion = str(result.get("conclusion") or "")
        if _mentions_foreign_entity(conclusion, target_ids):
            continue
        value = _claim_stock(conclusion)
        if value is not None and evidence_ids:
            stock_claims.append((agent_name, value, [str(item) for item in evidence_ids]))
    distinct_stock = {value for _agent, value, _ids in stock_claims}
    if len(distinct_stock) > 1:
        unresolved = True
        conflicts.append(
            {
                "type": "tool_fact_conflict",
                "category": "tool_fact",
                "priority": PRIORITY_RANK["tool_fact"],
                "participants": [agent for agent, _value, _ids in stock_claims],
                "claims": [
                    {"agent_name": agent, "stock": value, "evidence_ids": ids}
                    for agent, value, ids in stock_claims
                ],
                "winner": None,
                "loser": None,
                "resolved": False,
                "resolution": "同等级工具业务事实冲突，证据不可解，转人工 MANUAL",
            }
        )

    growth_actions: list[tuple[str, Any, str]] = []
    risk_high_agents: list[str] = []
    policy_agents: list[str] = []
    negative_fact_agents: list[str] = []
    negative_fact_evidence: list[str] = []
    for agent_name, result in expert_results.items():
        if not isinstance(result, dict):
            continue
        actions = result.get("suggested_actions") if isinstance(result.get("suggested_actions"), list) else []
        for action in actions:
            tool = _action_tool(action)
            if tool in _GROWTH_TOOLS or agent_name == "marketing_expert":
                growth_actions.append((agent_name, action, tool))
        conclusion = str(result.get("conclusion") or "")
        if str(result.get("risk_level") or "").upper() == "HIGH":
            risk_high_agents.append(agent_name)
        if _has_policy_word(conclusion):
            policy_agents.append(agent_name)
        if any(word in conclusion for word in _NEGATIVE_FACT_WORDS):
            negative_fact_agents.append(agent_name)
            for ev_id in result.get("evidence_ids") or []:
                negative_fact_evidence.append(str(ev_id))
    review_issues = review.get("issues") if isinstance(review.get("issues"), list) else []
    policy_issue = any(_has_policy_word(str(issue)) for issue in review_issues)
    for issue in review_issues:
        if any(word in str(issue).lower() for word in ("side_effect", "副作用", "fabricat", "编造", "直接执行")):
            review_blocked = True
        else:
            review_blocked = False
        if review_blocked:
            break

    # 2) Tool business facts (negative fact / insufficient stock) override growth suggestions.
    direct_tool_negative = False
    for record in evidence_records:
        if not isinstance(record, dict) or record.get("status") != "OK":
            continue
        data = record.get("data") if isinstance(record.get("data"), dict) else {}
        status_text = str(data.get("status") or "").upper()
        try:
            available = data.get("available")
            if isinstance(available, (int, float)) and available <= 0:
                direct_tool_negative = True
        except (TypeError, ValueError):
            pass
        if status_text in {"DELETED", "OFFLINE", "FAILED", "REJECTED", "COMPLIANCE_FAILED"}:
            direct_tool_negative = True
    if growth_actions and (negative_fact_agents or direct_tool_negative):
        participants = sorted(set(negative_fact_agents) | {agent for agent, _action, _tool in growth_actions})
        for _agent, action, _tool in growth_actions:
            blocked_actions.add(_action_key(action))
        conflicts.append(
            {
                "type": "tool_fact_over_growth",
                "category": "tool_fact",
                "priority": PRIORITY_RANK["tool_fact"],
                "participants": participants,
                "winner": "tool_fact",
                "loser": "growth",
                "winner_priority": PRIORITY_RANK["tool_fact"],
                "loser_priority": PRIORITY_RANK["growth"],
                "resolved": True,
                "evidence_ids": [item for item in negative_fact_evidence if item][:20],
                "resolution": "工具业务事实优先于增长建议，冲突的增长建议动作已抑制",
            }
        )

    # 3) Safety/policy overrides growth suggestions (and overrides risky growth).
    if growth_actions and (policy_agents or policy_issue):
        participants = sorted(set(policy_agents) | {agent for agent, _action, _tool in growth_actions})
        for _agent, action, _tool in growth_actions:
            blocked_actions.add(_action_key(action))
        conflicts.append(
            {
                "type": "safety_policy_over_growth",
                "category": "safety_policy",
                "priority": PRIORITY_RANK["safety_policy"],
                "participants": participants,
                "winner": "safety_policy",
                "loser": "growth",
                "winner_priority": PRIORITY_RANK["safety_policy"],
                "loser_priority": PRIORITY_RANK["growth"],
                "resolved": True,
                "resolution": "安全/政策优先于增长建议，冲突的增长建议动作已抑制",
            }
        )

    # 4) Inventory/fulfillment/funds high risk overrides growth suggestions.
    if growth_actions and risk_high_agents:
        participants = sorted(set(risk_high_agents) | {agent for agent, _action, _tool in growth_actions})
        for _agent, action, _tool in growth_actions:
            blocked_actions.add(_action_key(action))
        conflicts.append(
            {
                "type": "risk_over_growth",
                "category": "risk",
                "priority": PRIORITY_RANK["risk"],
                "participants": participants,
                "winner": "risk",
                "loser": "growth",
                "winner_priority": PRIORITY_RANK["risk"],
                "loser_priority": PRIORITY_RANK["growth"],
                "resolved": True,
                "resolution": "库存/履约/资金风险优先于增长建议，冲突的增长建议动作已抑制",
            }
        )

    # 5) Tool facts outrank policy statements when both are present but tool fact is not contradicted.
    if negative_fact_agents and policy_agents and not unresolved:
        participants = sorted(set(negative_fact_agents) | set(policy_agents))
        if len(participants) >= 2:
            conflicts.append(
                {
                    "type": "tool_fact_over_policy",
                    "category": "tool_fact",
                    "priority": PRIORITY_RANK["tool_fact"],
                    "participants": participants,
                    "winner": "tool_fact",
                    "loser": "safety_policy",
                    "winner_priority": PRIORITY_RANK["tool_fact"],
                    "loser_priority": PRIORITY_RANK["safety_policy"],
                    "resolved": True,
                    "resolution": "工具业务事实优先于次级政策/建议口径，事实结论保留",
                }
            )

    summary_parts = [entry["resolution"] for entry in conflicts]
    return {
        "conflicts": conflicts,
        "unresolved": unresolved,
        "blocked_actions": sorted(blocked_actions),
        "priority_order": list(PRIORITY_ORDER),
        "summary": "；".join(summary_parts) if summary_parts else "未发现跨专家冲突",
    }


__all__ = ["PRIORITY_ORDER", "PRIORITY_RANK", "resolve_conflicts"]
