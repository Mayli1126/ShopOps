"""Tool Registry backed by frozen `specs/tools/*.json` definitions (T20)."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
from typing import Any, Iterable, Literal

from pydantic import BaseModel, ConfigDict, Field, ValidationError, field_validator, model_validator

from app.model_gateway.contracts import ToolDefinition as ModelToolDefinition

HandlerType = Literal["JAVA", "AGENT_NATIVE"]
AccessType = Literal["read", "compute", "write"]
RiskLevel = Literal["low", "medium", "high"]
HitlMode = Literal["NONE", "CONFIRMATION", "APPROVAL"]

SYSTEM_ARGUMENT_FIELDS = frozenset(
    {
        "user_id",
        "store_id",
        "run_id",
        "step_id",
        "call_id",
        "idempotency_key",
        "trace_id",
        "request_id",
        "approval_id",
        "agent_run_id",
        "delegation_token",
        "service_token",
        "roles",
        "platform_role",
        "tenant_id",
    }
)


class ToolCatalogError(RuntimeError):
    """Tool catalog files are missing, malformed, duplicated or inconsistent."""


class ToolMetadata(BaseModel):
    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    name: str = Field(min_length=1, max_length=128, pattern=r"^[a-z][a-z0-9_]*$")
    version: str = Field(min_length=1, max_length=32)
    description: str = Field(min_length=1)
    handler: HandlerType
    access_type: AccessType
    risk_level: RiskLevel
    required_roles: list[str] = Field(min_length=1)
    hitl_mode: HitlMode
    action_type: str | None = None
    timeout_ms: int = Field(gt=0)
    retry_policy: dict[str, Any]
    idempotency_required: bool
    error_types: list[str]
    input_schema: dict[str, Any]
    output_schema: dict[str, Any]

    @field_validator("required_roles", "error_types")
    @classmethod
    def _non_empty_strings(cls, value: list[str], info: Any) -> list[str]:
        if any(not isinstance(item, str) or not item.strip() for item in value):
            raise ValueError(f"{info.field_name} must contain non-empty strings")
        return [item.strip() for item in value]

    @model_validator(mode="after")
    def _validate_metadata(self) -> "ToolMetadata":
        if self.input_schema.get("type") != "object":
            raise ValueError("input_schema must be an object schema")
        if self.output_schema.get("type") != "object":
            raise ValueError("output_schema must be an object schema")
        if self.handler == "AGENT_NATIVE" and self.access_type == "write":
            raise ValueError("AGENT_NATIVE tools cannot be write handlers")
        if self.access_type == "write" and not self.idempotency_required:
            raise ValueError("write tools must require idempotency")
        if self.hitl_mode != "NONE":
            if self.handler != "JAVA" or self.access_type != "write":
                raise ValueError("HITL tools must be JAVA write handlers")
            if not self.action_type:
                raise ValueError("HITL tools require action_type")
        else:
            if self.action_type is not None:
                raise ValueError("action_type must be null when hitl_mode is NONE")
        properties = self.input_schema.get("properties") or {}
        if not isinstance(properties, dict):
            raise ValueError("input_schema.properties must be an object")
        forbidden = set(properties).intersection(SYSTEM_ARGUMENT_FIELDS)
        if forbidden:
            raise ValueError(f"input_schema contains system fields: {sorted(forbidden)}")
        return self


_DOMAIN_PREFIXES: tuple[tuple[str, tuple[str, ...]], ...] = (
    ("PRODUCT", ("get_product", "list_products", "create_product", "update_product", "generate_listing", "check_product", "propose_product", "search_policy")),
    ("INVENTORY", ("list_low_stock", "get_sales_trend", "get_inventory", "list_purchase_orders", "propose_purchase_order", "propose_inventory", "purchase_order")),
    ("ADS", ("query_ad_", "find_low_roas", "explain_ad_", "get_ad_", "import_ads", "propose_campaign", "resume_ad_", "pause_ad_", "update_ad_")),
    ("SUPPORT", ("get_order_detail", "get_logistics_status", "list_support", "get_support", "draft_customer", "send_customer", "transfer_to_human", "contact_customer", "mark_order_risk")),
    ("ANOMALY", ("scan_order_anomalies", "list_anomaly", "get_anomaly", "search_sop", "save_anomaly", "verify_anomaly", "close_anomaly", "expedite_warehouse", "propose_reship")),
    ("MARKETING", ("list_flash_sale", "get_flash_sale", "create_flash_sale", "propose_flash_sale", "pause_flash_sale", "resume_flash_sale", "end_flash_sale", "analyze_coupon", "create_coupon", "propose_coupon", "pause_coupon", "resume_coupon", "end_coupon", "check_promotion_risk")),
    ("AFTERSALES", ("propose_refund", "propose_compensation")),
)


def tool_domain(name: str) -> str:
    for domain, prefixes in _DOMAIN_PREFIXES:
        if any(name.startswith(prefix) for prefix in prefixes):
            return domain
    return "GENERAL"


def _canonical_json(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


class ToolRegistry:
    """Immutable loaded catalog with deterministic hash and role/domain filtering."""

    def __init__(self, tools: Iterable[ToolMetadata], *, source_dir: Path | None = None) -> None:
        ordered = sorted(tools, key=lambda item: item.name)
        names = [item.name for item in ordered]
        if len(names) != len(set(names)):
            raise ToolCatalogError("duplicate tool names in catalog")
        if not ordered:
            raise ToolCatalogError("tool catalog is empty")
        self._tools: dict[str, ToolMetadata] = {item.name: item for item in ordered}
        self.source_dir = source_dir
        canonical_catalog = [item.model_dump(mode="json") for item in ordered]
        self.catalog_hash = hashlib.sha256(_canonical_json(canonical_catalog).encode("utf-8")).hexdigest()
        self.harness_version = f"tools-{self.catalog_hash[:16]}"

    def __len__(self) -> int:
        return len(self._tools)

    def all_tools(self) -> list[ToolMetadata]:
        return list(self._tools.values())

    def get(self, name: str) -> ToolMetadata | None:
        return self._tools.get(name)

    def require(self, name: str) -> ToolMetadata:
        tool = self._tools.get(name)
        if tool is None:
            raise KeyError(name)
        return tool

    def filter_tools(
        self,
        roles: Iterable[str],
        *,
        domains: Iterable[str] | None = None,
        expert_allowlist: Iterable[str] | None = None,
    ) -> list[ToolMetadata]:
        role_set = {role.strip().upper() for role in roles if isinstance(role, str) and role.strip()}
        domain_set = {domain.strip().upper() for domain in domains or [] if isinstance(domain, str) and domain.strip()}
        allow_set = (
            {name.strip() for name in expert_allowlist if isinstance(name, str) and name.strip()}
            if expert_allowlist is not None
            else None
        )
        available: list[ToolMetadata] = []
        for tool in self._tools.values():
            if not role_set.intersection(role.upper() for role in tool.required_roles):
                continue
            if domain_set and tool_domain(tool.name) not in domain_set:
                continue
            if allow_set is not None and tool.name not in allow_set:
                continue
            available.append(tool)
        return available

    def model_tool_definitions(self, tools: Iterable[ToolMetadata]) -> list[ModelToolDefinition]:
        return [
            ModelToolDefinition(
                name=tool.name,
                description=tool.description,
                parameters=tool.input_schema,
            )
            for tool in tools
            if tool.name in self._tools
        ]


def default_tools_dir() -> Path:
    return Path(__file__).resolve().parents[3] / "specs" / "tools"


def resolve_tools_dir(explicit: Path | str | None = None) -> Path:
    if explicit is not None:
        path = Path(explicit)
        if not path.is_absolute():
            path = (Path.cwd() / path).resolve()
        return path
    return default_tools_dir()


def load_tool_registry(tools_dir: Path | str | None = None) -> ToolRegistry:
    directory = resolve_tools_dir(tools_dir)
    if not directory.is_dir():
        raise ToolCatalogError(f"tool catalog directory not found: {directory}")
    files = sorted(directory.glob("*.json"))
    if not files:
        raise ToolCatalogError(f"no tool definition files found in {directory}")
    tools: list[ToolMetadata] = []
    seen: set[str] = set()
    for path in files:
        try:
            raw = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            raise ToolCatalogError(f"failed to read tool definition {path.name}") from exc
        documents = raw if isinstance(raw, list) else [raw]
        for document in documents:
            if not isinstance(document, dict):
                raise ToolCatalogError(f"tool definition must be an object: {path.name}")
            try:
                tool = ToolMetadata.model_validate(document)
            except ValidationError as exc:
                fields = ", ".join(".".join(str(p) for p in err["loc"]) for err in exc.errors())
                raise ToolCatalogError(f"invalid tool definition in {path.name}: {fields}") from exc
            if path.stem != tool.name:
                raise ToolCatalogError(f"tool file name {path.stem} does not match tool name {tool.name}")
            if tool.name in seen:
                raise ToolCatalogError(f"duplicate tool definition: {tool.name}")
            seen.add(tool.name)
            tools.append(tool)
    return ToolRegistry(tools, source_dir=directory)
