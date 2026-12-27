"""Policy precheck, JSON-schema validation and §7.10 failure classification (T20/T21)."""
from __future__ import annotations

import hashlib
import json
from dataclasses import dataclass
from typing import Any, Iterable

import jsonschema
from jsonschema import Draft202012Validator, FormatChecker

from app.core.errors import AppError, ErrorCode
from app.tools.registry import SYSTEM_ARGUMENT_FIELDS, ToolMetadata, ToolRegistry


class ToolPolicyError(AppError):
    def __init__(self, code: ErrorCode | str, message: str, *, stage: str = "policy") -> None:
        super().__init__(code, message, stage=stage)


def canonical_args_hash(args: dict[str, Any]) -> str:
    canonical = json.dumps(args, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def _find_forbidden_system_field(value: Any, path: tuple[str, ...] = ()) -> str | None:
    if isinstance(value, dict):
        for key, item in value.items():
            key_text = str(key)
            if key_text.lower() in SYSTEM_ARGUMENT_FIELDS:
                return ".".join((*path, key_text))
            nested = _find_forbidden_system_field(item, (*path, key_text))
            if nested:
                return nested
    elif isinstance(value, list):
        for index, item in enumerate(value):
            nested = _find_forbidden_system_field(item, (*path, str(index)))
            if nested:
                return nested
    return None


def validate_tool_arguments(tool: ToolMetadata, args: dict[str, Any]) -> None:
    """Reject system/identity fields and validate JSON Schema without leaking raw values."""
    if not isinstance(args, dict):
        raise ToolPolicyError(ErrorCode.VALIDATION_ERROR, "tool arguments must be an object", stage="tool_args")
    forbidden = _find_forbidden_system_field(args)
    if forbidden:
        raise ToolPolicyError(
            ErrorCode.VALIDATION_ERROR,
            "tool arguments must not contain identity or system fields",
            stage="tool_args",
        )
    validator = Draft202012Validator(tool.input_schema, format_checker=FormatChecker())
    errors = sorted(validator.iter_errors(args), key=lambda err: list(err.absolute_path))
    if errors:
        first = errors[0]
        field = ".".join(str(part) for part in first.absolute_path) or "$"
        raise ToolPolicyError(
            ErrorCode.VALIDATION_ERROR,
            f"tool arguments failed schema validation at {field}",
            stage="tool_args",
        )


@dataclass(frozen=True)
class PolicyDecision:
    allowed: bool
    code: ErrorCode | None = None
    message: str | None = None
    requires_human: bool = False
    hitl_mode: str = "NONE"


class PolicyEngine:
    """Pre-execution checks: tool allowlist, roles, HITL expectations and argument safety."""

    def __init__(
        self,
        registry: ToolRegistry,
        *,
        domains: Iterable[str] | None = None,
        expert_allowlist: Iterable[str] | None = None,
    ) -> None:
        self.registry = registry
        self.domains = tuple(domains or ())
        self.expert_allowlist = tuple(expert_allowlist) if expert_allowlist is not None else None

    def available_tool_names(self, roles: Iterable[str]) -> set[str]:
        return {
            tool.name
            for tool in self.registry.filter_tools(
                roles,
                domains=self.domains or None,
                expert_allowlist=self.expert_allowlist,
            )
        }

    def precheck(self, tool: ToolMetadata, args: dict[str, Any], roles: Iterable[str]) -> PolicyDecision:
        available = self.available_tool_names(roles)
        if tool.name not in available:
            return PolicyDecision(
                allowed=False,
                code=ErrorCode.FORBIDDEN,
                message="tool is not permitted for the caller role or agent scope",
            )
        if tool.handler == "AGENT_NATIVE" and tool.access_type == "write":
            return PolicyDecision(
                allowed=False,
                code=ErrorCode.FORBIDDEN,
                message="native tools cannot write business data",
            )
        try:
            validate_tool_arguments(tool, args)
        except ToolPolicyError as exc:
            return PolicyDecision(allowed=False, code=exc.code, message=exc.message)
        return PolicyDecision(
            allowed=True,
            requires_human=tool.hitl_mode != "NONE",
            hitl_mode=tool.hitl_mode,
        )


_FAILURE_CATEGORY_BY_CODE: dict[str, str] = {
    "FORBIDDEN": "POLICY_DENIED",
    "CROSS_STORE_ACCESS": "POLICY_DENIED",
    "APPROVAL_REQUIRED": "APPROVAL_REQUIRED",
    "CONFIRMATION_REQUIRED": "APPROVAL_REQUIRED",
    "APPROVAL_REJECTED": "APPROVAL_REJECTED",
    "APPROVAL_REVISION_REQUESTED": "APPROVAL_REJECTED",
    "APPROVAL_EXPIRED": "APPROVAL_REJECTED",
    "APPROVAL_EXECUTION_FAILED": "EXECUTION_FAILED",
    "STATE_CONFLICT": "STATE_CONFLICT",
    "VERSION_CONFLICT": "STATE_CONFLICT",
    "APPROVAL_PARAMS_CHANGED": "STATE_CONFLICT",
    "RAG_NO_ANSWER": "RAG_NO_ANSWER",
    "RAG_CITATION": "RAG_CITATION",
    "MODEL_FORMAT": "MODEL_FORMAT",
    "MODEL_TIMEOUT": "MODEL_TIMEOUT",
    "TOOL_TIMEOUT": "TOOL_TIMEOUT",
    "DELEGATION_EXPIRED": "DELEGATION_EXPIRED",
    "VALIDATION_ERROR": "TOOL_ARGS",
    "TOOL_NOT_FOUND": "TOOL_SELECTION",
    "TOOL_FAILED": "TOOL_ARGS",
    "MODEL_FAILED": "MODEL_FORMAT",
    "INTERNAL_ERROR": "EXECUTION_FAILED",
}


def classify_failure(error_code: str | None, *, terminal_reason: str | None = None, stage: str | None = None) -> str | None:
    """Map a stable error code / terminal reason to the §7.10 failure category enum."""
    if terminal_reason == "MANUAL_TAKEOVER":
        return "MANUAL_TAKEOVER"
    if terminal_reason == "DELEGATION_EXPIRED":
        return "DELEGATION_EXPIRED"
    if terminal_reason == "BUDGET_EXCEEDED":
        return "BUDGET_EXCEEDED"
    if terminal_reason == "LOOP_DETECTED":
        return "BUDGET_EXCEEDED"
    if terminal_reason == "TOOL_FAILED":
        return "EXECUTION_FAILED"
    if error_code:
        if error_code in _FAILURE_CATEGORY_BY_CODE:
            if error_code == "VALIDATION_ERROR" and stage == "tool_args":
                return "TOOL_ARGS"
            if error_code == "VALIDATION_ERROR" and stage in {"intent", "run_create"}:
                return "INTENT_ERROR"
            return _FAILURE_CATEGORY_BY_CODE[error_code]
    if stage == "intent":
        return "INTENT_ERROR"
    if stage in {"tool_args", "tool_selection"}:
        return "TOOL_ARGS" if stage == "tool_args" else "TOOL_SELECTION"
    return None
