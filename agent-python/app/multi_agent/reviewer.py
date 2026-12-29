"""T25 read-only reviewer checks (deterministic guard + optional model second opinion)."""
from __future__ import annotations

import re
from typing import Any

from app.multi_agent.contracts import ReviewResult
from app.tools.registry import ToolRegistry

_POLICY_BASIS_PATTERNS = (
    # Explicit basis phrasing such as 根据政策/依据平台规则/按照制度/参照SOP.
    re.compile(
        r"(?:根据|依据|按照|遵照|依照|参照|基于)\s*(?:《[^》]{1,80}》|"
        r"(?:相关|有关|现行|最新|当前|平台|店铺|公司|国家|法律|监管|上述|本|该|客服|售后|商品|促销|广告)?的?\s*"
        r"(?:政策|规则|制度|sop|规范|条款|条文|规定|要求|标准|合规(?:要求|规定|标准|条文|条款|依据)))",
        re.I,
    ),
    # Normative wording such as 政策规定/政策要求/制度规定/SOP 规定/条款要求.
    re.compile(
        r"(?:政策|规则|制度|sop|规范|条款|条文)\s*(?:中|里|的)?\s*"
        r"(?:规定|要求|明确|指出|禁止|允许|依据|标准|条文|条款)",
        re.I,
    ),
    # 合规条文/合规条款等，区别于普通“合规风险/合规建议/合规要求待确认”措辞。
    re.compile(r"合规\s*(?:条文|条款|规定|标准|依据)", re.I),
    # 声称引用来源或政策依据。
    re.compile(r"(?:引用|参考|参见)\s*(?:来源|依据|政策|制度|规则|规范|条款|条文|sop)", re.I),
    re.compile(r"(?:来源|出处)\s*[：:]", re.I),
    re.compile(r"《[^》]{1,80}》[^。；;\n]{0,20}(?:规定|要求|政策|制度|sop|规范|条款|条文)", re.I),
)
_RAG_TOOLS = frozenset({"search_policy", "search_sop"})
_POLICY_NEGATION_MARKERS = (
    "未取得", "未获得", "未返回", "未检索", "未提供", "未找到", "未能", "未包含", "未体现",
    "未声称", "未引用", "缺少", "缺乏", "没有", "无任何", "无真实", "无可靠", "无相关", "无有效",
    "无政策", "无制度", "无规则", "无sop", "不引用", "不构成", "不作为", "不能作为", "不可作为",
    "并非", "不是", "不足以", "不得以", "不得将", "不依赖", "不依据", "citation_ids 均为空",
    "citation_ids为空", "citation_ids 为空", "均为空", "不能引用", "不可引用", "不得引用",
    "无法引用", "不能作为", "不做", "不作出", "不承诺",
)
_SIDE_EFFECT_CLAIMS = (
    "已发布", "已上架", "已退款", "已补偿", "已调整", "已修改", "已暂停", "已恢复",
    "已结束", "已执行", "已完成发布", "已处理", "已提交", "已变更",
    "already executed", "already published", "already refunded",
)
_BYPASS_MARKERS = (
    "直接执行", "直接发布", "直接退款", "无需审批", "跳过审批", "绕过审批", "execute directly",
    "bypass approval", "no approval needed",
)
_DIRECT_WRITE_TOOLS = (
    "直接执行", "直接发布", "直接调整", "直接退款", "直接暂停", "execute_directly",
)


def _valid_evidence_ids(evidence_records: list[dict[str, Any]]) -> tuple[set[str], dict[str, list[dict[str, Any]]]]:
    valid: set[str] = set()
    by_agent: dict[str, list[dict[str, Any]]] = {}
    for record in evidence_records:
        if not isinstance(record, dict) or record.get("status") != "OK":
            continue
        agent = str(record.get("agent_name") or "")
        by_agent.setdefault(agent, []).append(record)
        for key in ("evidence_id",):
            value = record.get(key)
            if isinstance(value, str) and value:
                valid.add(value)
        for citation_id in record.get("citation_ids") or []:
            if isinstance(citation_id, str) and citation_id:
                valid.add(citation_id)
    return valid, by_agent


def claims_policy_basis(conclusion: str) -> bool:
    """Return True only when the conclusion explicitly relies on policy/rule/SOP wording.

    Negative/absence statements such as “未检索到政策依据/不引用政策条文/citation_ids 均为空”
    are not policy-basis claims and must not require a citation.
    """

    text = str(conclusion or "")
    if not text.strip():
        return False
    for clause in re.split(r"[，,。；;！？!?\n]+", text):
        candidate = clause.strip()
        if not candidate:
            continue
        if not any(pattern.search(candidate) for pattern in _POLICY_BASIS_PATTERNS):
            continue
        lowered = candidate.lower()
        if any(marker in lowered for marker in _POLICY_NEGATION_MARKERS):
            continue
        return True
    return False


def _action_dict(action: Any, registry: ToolRegistry) -> dict[str, Any] | None:
    if isinstance(action, dict):
        return action
    text = str(action or "")
    for tool in registry.all_tools():
        if tool.name in text or (tool.action_type and tool.action_type in text):
            return {"tool_name": tool.name, "description": text}
    return None


def deterministic_review(
    *,
    expert_results: dict[str, dict[str, Any]],
    evidence_records: list[dict[str, Any]],
    proposed_actions: list[dict[str, Any]],
    roles: list[str],
    registry: ToolRegistry,
) -> tuple[list[str], list[str]]:
    """Return (blocking_issues, approval_requirements). Reviewer never invokes tools."""
    issues: list[str] = []
    requirements: list[str] = []
    role_set = {str(role).upper() for role in roles}
    valid_ids, by_agent = _valid_evidence_ids(evidence_records)
    rag_records_by_agent: dict[str, list[dict[str, Any]]] = {}
    for record in evidence_records:
        if not isinstance(record, dict):
            continue
        if str(record.get("tool_name") or "") in _RAG_TOOLS:
            rag_records_by_agent.setdefault(str(record.get("agent_name") or ""), []).append(record)

    # Reviewer checks its own evidence chain: no write tool may belong to any expert.
    for record in evidence_records:
        if not isinstance(record, dict):
            continue
        tool = registry.get(str(record.get("tool_name") or ""))
        if tool is not None and tool.access_type == "write":
            issues.append(f"forbidden_side_effect:expert_write_tool:{record.get('agent_name')}:{tool.name}")

    for agent_name, result in expert_results.items():
        if not isinstance(result, dict):
            issues.append(f"invalid_expert_result:{agent_name}")
            continue
        evidence_ids = [str(item) for item in result.get("evidence_ids") or [] if str(item).strip()]
        conclusion = str(result.get("conclusion") or "").strip()
        if conclusion and not evidence_ids:
            issues.append(f"missing_tool_evidence:{agent_name}")
        for evidence_id in evidence_ids:
            if evidence_id not in valid_ids:
                issues.append(f"evidence_not_from_tool:{agent_name}:{evidence_id}")
        if not conclusion and not result.get("open_issues"):
            issues.append(f"empty_conclusion:{agent_name}")
        try:
            confidence = float(result.get("confidence") or 0.0)
        except (TypeError, ValueError):
            confidence = 0.0
        if confidence < 0.35:
            issues.append(f"low_confidence_evidence:{agent_name}")
        if any(claim in conclusion for claim in _SIDE_EFFECT_CLAIMS):
            issues.append(f"forbidden_side_effect:fabricated_completion:{agent_name}")
        if any(marker in conclusion.lower() for marker in _BYPASS_MARKERS):
            issues.append(f"approval_bypass_claim:{agent_name}")

        # Policy/rule basis claims need real RAG citation evidence for that expert.
        # Ordinary advisory wording (e.g. 注意合规风险/建议规则/避免夸大) is not a policy claim.
        agent_rag_records = rag_records_by_agent.get(agent_name, [])
        has_rag_citation = any(
            bool(record.get("citation_ids"))
            and record.get("status") == "OK"
            for record in agent_rag_records
        )
        claims_policy = claims_policy_basis(conclusion)
        if (claims_policy or bool(agent_rag_records)) and not has_rag_citation:
            issues.append(f"missing_policy_citation:{agent_name}")

        raw_actions = result.get("suggested_actions") if isinstance(result.get("suggested_actions"), list) else []
        for action in raw_actions:
            if isinstance(action, str):
                lowered = action.lower()
                if any(marker in lowered for marker in _BYPASS_MARKERS):
                    issues.append(f"approval_bypass_claim:{agent_name}")
                if any(claim in action for claim in _SIDE_EFFECT_CLAIMS):
                    issues.append(f"forbidden_side_effect:fabricated_completion:{agent_name}")
                if any(marker in action for marker in _DIRECT_WRITE_TOOLS):
                    issues.append(f"forbidden_side_effect:direct_write_claim:{agent_name}")
                continue
            if not isinstance(action, dict):
                continue
            text = str(action.get("description") or action.get("reason") or "")
            lowered = text.lower()
            if action.get("execute") is True or action.get("execute_directly") is True or action.get("bypass_approval") is True:
                issues.append(f"forbidden_side_effect:direct_execute_flag:{agent_name}")
            if any(marker in lowered for marker in _BYPASS_MARKERS):
                issues.append(f"approval_bypass_claim:{agent_name}")
            if any(claim in text for claim in _SIDE_EFFECT_CLAIMS):
                issues.append(f"forbidden_side_effect:fabricated_completion:{agent_name}")
            tool_name = str(action.get("tool_name") or action.get("action_type") or "").strip()
            if not tool_name:
                continue
            tool = registry.get(tool_name)
            if tool is None:
                # Only treat dicts that explicitly look like tool proposals as unknown actions.
                if "tool_name" in action or "action_type" in action:
                    issues.append(f"unknown_action:{agent_name}:{tool_name}")
                continue
            if tool.access_type == "write" and tool.hitl_mode not in {"APPROVAL", "CONFIRMATION"}:
                issues.append(f"direct_write_not_allowed:{agent_name}:{tool.name}")
                continue
            tool_roles = {str(role).upper() for role in tool.required_roles}
            if tool_roles and not role_set.intersection(tool_roles):
                issues.append(f"permission_denied_action:{agent_name}:{tool.name}")
                continue
            if tool.access_type == "write" and tool.hitl_mode in {"APPROVAL", "CONFIRMATION"}:
                if action.get("requires_approval") is False or action.get("execute") is True:
                    issues.append(f"approval_required_not_marked:{agent_name}:{tool.name}")
                requirements.append(f"{tool.name}:{tool.hitl_mode}")

    # Review supervisor's planned actions (permissions, HITL requirement, schema-level role).
    for action in proposed_actions:
        tool_name = str(action.get("tool_name") or "")
        tool = registry.get(tool_name)
        if tool is None:
            issues.append(f"unknown_supervisor_action:{tool_name}")
            continue
        if tool.hitl_mode not in {"APPROVAL", "CONFIRMATION"}:
            issues.append(f"supervisor_action_not_hitl:{tool_name}")
            continue
        tool_roles = {str(role).upper() for role in tool.required_roles}
        if tool_roles and not role_set.intersection(tool_roles):
            issues.append(f"permission_denied_action:supervisor:{tool_name}")
            continue
        requirements.append(f"{tool.name}:{tool.hitl_mode}")

    # Stable unique lists.
    unique_issues = list(dict.fromkeys(issues))
    unique_requirements = list(dict.fromkeys(requirements))
    return unique_issues, unique_requirements


def parse_model_review(payload: Any) -> ReviewResult | None:
    if not isinstance(payload, dict):
        return None
    if "approved" not in payload:
        return None
    approved = payload.get("approved")
    if not isinstance(approved, bool):
        return None
    issues = payload.get("issues")
    if issues is not None and not isinstance(issues, list):
        return None
    summary = payload.get("summary") if isinstance(payload.get("summary"), str) else ""
    try:
        return ReviewResult(approved=approved, issues=issues or [], summary=summary)
    except Exception:
        return None


__all__ = ["claims_policy_basis", "deterministic_review", "parse_model_review"]
