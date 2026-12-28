"""Dynamic Skill manifests and resolver (T24 P0-1)."""
from app.skills.contracts import SkillManifest, SkillResolution
from app.skills.manifests import (
    BUILTIN_SKILL_MANIFESTS,
    CUSTOMER_SERVICE_TOOLS,
    SKILL_MANIFESTS,
)
from app.skills.resolver import (
    CUSTOMER_INTENTS,
    SkillRegistry,
    SkillResolver,
    create_default_skill_resolver,
)

__all__ = [
    "BUILTIN_SKILL_MANIFESTS",
    "CUSTOMER_INTENTS",
    "CUSTOMER_SERVICE_TOOLS",
    "SKILL_MANIFESTS",
    "SkillManifest",
    "SkillRegistry",
    "SkillResolution",
    "SkillResolver",
    "create_default_skill_resolver",
]
