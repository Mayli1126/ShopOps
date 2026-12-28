"""Skill registry and resolver: intersects manifests with ToolRegistry role permissions."""
from __future__ import annotations

from typing import Any, Iterable

from app.skills.contracts import SkillManifest, SkillResolution
from app.skills.manifests import BUILTIN_SKILL_MANIFESTS
from app.tools.registry import ToolRegistry, load_tool_registry

CUSTOMER_INTENTS = frozenset(
    {
        "ORDER_STATUS",
        "LOGISTICS",
        "PRODUCT_INFO",
        "INVENTORY",
        "REFUND_RETURN",
        "MODIFY_ADDRESS",
        "COMPLAINT",
        "URGENT",
        "HUMAN",
    }
)
_DOMAIN_TO_SKILL = {
    "PRODUCT": "product_ops",
    "INVENTORY": "inventory_ops",
    "ADS": "ads_ops",
    "AD": "ads_ops",
    "ANOMALY": "anomaly_ops",
    "MARKETING": "marketing_ops",
    "SUPPORT": "customer_service",
    "CUSTOMER_SERVICE": "customer_service",
    "CUSTOMER": "customer_service",
    "GENERAL": "ops_general",
    "OPS": "ops_general",
    "OPS_GENERAL": "ops_general",
}


class SkillRegistry:
    def __init__(self, manifests: Iterable[SkillManifest] | None = None) -> None:
        items = list(manifests) if manifests is not None else list(BUILTIN_SKILL_MANIFESTS.values())
        self._manifests: dict[str, SkillManifest] = {item.skill_id: item for item in items}

    def get(self, skill_id: str) -> SkillManifest | None:
        return self._manifests.get(skill_id)

    def require(self, skill_id: str) -> SkillManifest:
        manifest = self.get(skill_id)
        if manifest is None:
            raise KeyError(skill_id)
        return manifest

    def all(self) -> list[SkillManifest]:
        return list(self._manifests.values())

    def register(self, manifest: SkillManifest) -> None:
        self._manifests[manifest.skill_id] = manifest


class SkillResolver:
    def __init__(
        self,
        tool_registry: ToolRegistry | None = None,
        skill_registry: SkillRegistry | None = None,
    ) -> None:
        self.tool_registry = tool_registry or load_tool_registry()
        self.skill_registry = skill_registry or SkillRegistry()

    def _select_skill_ids(
        self,
        domain: str | None,
        intent: str | None,
        agent_name: str | None,
    ) -> list[str]:
        selected: list[str] = []
        if agent_name:
            token = str(agent_name).strip().lower()
            if self.skill_registry.get(token) is not None:
                selected.append(token)
        domain_token = (domain or "").strip().upper()
        intent_token = (intent or "").strip().upper()
        if intent_token and intent_token in CUSTOMER_INTENTS:
            if "customer_service" not in selected:
                selected.append("customer_service")
        if domain_token:
            mapped = _DOMAIN_TO_SKILL.get(domain_token)
            if mapped is None and domain_token in CUSTOMER_INTENTS:
                mapped = "customer_service"
            if mapped is None and self.skill_registry.get(domain_token.lower()) is not None:
                mapped = domain_token.lower()
            if mapped and mapped not in selected:
                selected.append(mapped)
        if not selected:
            selected.append("ops_general")
        return selected

    def resolve(
        self,
        roles: Iterable[str],
        domain_or_intent: str | None = None,
        agent_name: str | None = None,
        mcp_scope: Iterable[str] | dict[str, Any] | None = None,
        *,
        domain: str | None = None,
        intent: str | None = None,
    ) -> SkillResolution:
        role_set = {str(role).strip().upper() for role in roles if str(role).strip()}
        resolved_domain = domain if domain is not None else domain_or_intent
        resolved_intent = intent
        if resolved_intent is None and domain_or_intent:
            candidate = str(domain_or_intent).strip().upper()
            if candidate in CUSTOMER_INTENTS:
                resolved_intent = candidate
                resolved_domain = None
        candidate_skills = self._select_skill_ids(resolved_domain, resolved_intent, agent_name)

        scope_skills: set[str] | None = None
        scope_tools: set[str] | None = None
        if isinstance(mcp_scope, dict):
            raw_skills = mcp_scope.get("skills")
            raw_tools = mcp_scope.get("tools")
            if raw_skills:
                scope_skills = {str(item).strip().lower() for item in raw_skills}
            if raw_tools:
                scope_tools = {str(item).strip() for item in raw_tools}
        elif mcp_scope:
            tokens = [str(item).strip() for item in mcp_scope if str(item).strip()]
            skill_tokens = {token.lower() for token in tokens if self.skill_registry.get(token.lower())}
            if skill_tokens:
                scope_skills = skill_tokens
            tool_tokens = {token for token in tokens if self.tool_registry.get(token) is not None}
            if tool_tokens:
                scope_tools = tool_tokens

        if scope_skills:
            restricted = [skill for skill in candidate_skills if skill in scope_skills]
            candidate_skills = restricted or sorted(scope_skills)

        injected: list[str] = []
        allowed: list[str] = []
        hitl_policy: dict[str, str] = {}
        prompt_refs: list[str] = []
        limits: dict[str, Any] = {}
        for skill_id in candidate_skills:
            manifest = self.skill_registry.get(skill_id)
            if manifest is None:
                continue
            manifest_roles = {role.upper() for role in manifest.required_roles}
            if manifest_roles and not role_set.intersection(manifest_roles):
                continue
            injected.append(manifest.skill_id)
            if manifest.prompt_ref and manifest.prompt_ref not in prompt_refs:
                prompt_refs.append(manifest.prompt_ref)
            limits.update(manifest.limits)
            for tool_name in manifest.allowed_tools:
                tool = self.tool_registry.get(tool_name)
                if tool is None:
                    continue
                if scope_tools is not None and tool_name not in scope_tools:
                    continue
                tool_roles = {role.upper() for role in tool.required_roles}
                if not role_set.intersection(tool_roles):
                    continue
                if tool_name not in allowed:
                    allowed.append(tool_name)
                hitl_policy[tool_name] = manifest.hitl_policy.get(tool_name, tool.hitl_mode)
        return SkillResolution(
            injected_skills=injected,
            allowed_tools=allowed,
            hitl_policy=hitl_policy,
            prompt_refs=prompt_refs,
            limits=limits,
        )


def create_default_skill_resolver(tool_registry: ToolRegistry | None = None) -> SkillResolver:
    return SkillResolver(tool_registry=tool_registry, skill_registry=SkillRegistry())


__all__ = [
    "CUSTOMER_INTENTS",
    "SkillRegistry",
    "SkillResolver",
    "create_default_skill_resolver",
]
