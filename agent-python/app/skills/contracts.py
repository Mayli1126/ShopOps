"""Skill manifest and resolution contracts (D30 / T24 P0-1)."""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any


@dataclass(frozen=True)
class SkillManifest:
    skill_id: str
    name: str
    domain: str
    allowed_tools: tuple[str, ...]
    required_roles: tuple[str, ...]
    hitl_policy: dict[str, str] = field(default_factory=dict)
    prompt_ref: str = ""
    limits: dict[str, Any] = field(default_factory=dict)


class SkillResolution(dict):
    """Dict-compatible resolution record with attribute access for convenience."""

    @property
    def injected_skills(self) -> list[str]:
        return list(self.get("injected_skills") or [])

    @property
    def allowed_tools(self) -> list[str]:
        return list(self.get("allowed_tools") or [])

    @property
    def hitl_policy(self) -> dict[str, str]:
        return dict(self.get("hitl_policy") or {})

    @property
    def prompt_refs(self) -> list[str]:
        return list(self.get("prompt_refs") or [])

    @property
    def limits(self) -> dict[str, Any]:
        return dict(self.get("limits") or {})
