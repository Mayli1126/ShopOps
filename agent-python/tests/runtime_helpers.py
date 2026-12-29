"""Shared fakes and fixtures for T20/T21 tests."""
from __future__ import annotations

import uuid
from datetime import datetime, timedelta
from typing import Any, Callable

from app.runtime.time_utils import utc_now
from app.tools.contracts import StoredToolCall, ToolGatewayResult, ToolInvokeResult
from app.tools.java_client import (
    ApprovalCancelResult,
    AuthzDecision,
    DelegationCredential,
    JavaClientError,
)


class InMemoryToolCallStore:
    def __init__(self) -> None:
        self.rows: list[StoredToolCall] = []

    def find_by_call(self, run_id: str, call_id: str) -> StoredToolCall | None:
        for row in reversed(self.rows):
            if row.run_id == run_id and row.call_id == call_id:
                return row
        return None

    def insert_call(self, record: StoredToolCall) -> None:
        self.rows.append(record)

    def finish_call(
        self,
        record_id: str,
        *,
        status: str,
        result_json_redacted: Any | None,
        error_code: str | None,
        approval_id: str | None,
        duration_ms: int,
        finished_at: datetime,
        updated_at: datetime,
    ) -> None:
        for row in self.rows:
            if row.id == record_id:
                row.status = status
                row.result_json_redacted = result_json_redacted
                row.error_code = error_code
                row.approval_id = approval_id
                row.duration_ms = duration_ms
                row.finished_at = finished_at
                row.updated_at = updated_at
                return
        raise AssertionError(f"record not found: {record_id}")


class FakeJavaClient:
    """Deterministic in-process Java internal API stand-in."""

    def __init__(
        self,
        *,
        roles_by_store: dict[str, list[str]] | None = None,
        roles_by_user_store: dict[tuple[str, str], list[str]] | None = None,
        strict_roles: bool = False,
        denied_users: set[str] | None = None,
        authz_error: Exception | None = None,
        delegation_error: Exception | None = None,
        delegation_token: str = "delegated-secret-token-value",
        expires_at: datetime | None = None,
        tool_responder: Callable[..., Any] | None = None,
        tool_results: dict[str, ToolInvokeResult] | None = None,
        approval_cancel_error: Exception | None = None,
        approval_cancel_result: ApprovalCancelResult | None = None,
        approval_cancel_responder: Callable[..., Any] | None = None,
    ) -> None:
        self.roles_by_store = roles_by_store or {}
        self.roles_by_user_store = roles_by_user_store or {}
        self.strict_roles = strict_roles
        self.denied_users = denied_users or set()
        self.authz_error = authz_error
        self.delegation_error = delegation_error
        self.delegation_token = delegation_token
        self.expires_at = expires_at or (utc_now() + timedelta(hours=48))
        self.tool_responder = tool_responder
        self.tool_results = tool_results or {}
        self.approval_cancel_error = approval_cancel_error
        self.approval_cancel_result = approval_cancel_result
        self.approval_cancel_responder = approval_cancel_responder
        self.authz_calls: list[dict[str, Any]] = []
        self.delegation_calls: list[dict[str, Any]] = []
        self.tool_calls: list[dict[str, Any]] = []
        self.approval_cancel_calls: list[dict[str, Any]] = []
        self.eval_stores: list[dict[str, Any]] = []
        self.eval_fixtures: list[dict[str, Any]] = []
        self.eval_verifications: list[dict[str, Any]] = []
        self.eval_cleanups: list[dict[str, Any]] = []
        self.eval_ref_map: dict[str, str] = {
            "product": str(uuid.uuid4()),
            "sku": str(uuid.uuid4()),
        }
        self.eval_verify_passed: bool = True
        self.eval_checks: list[dict[str, Any]] = [
            {"id": "smoke_business_state", "mandatory": True, "passed": True, "expected": {}, "actual": {}, "evidence": {}}
        ]
        self.eval_failure_type: str | None = None

    async def check_authz(
        self,
        *,
        user_id: str,
        store_id: str,
        permission: str | None = None,
        trace_id: str | None = None,
    ) -> AuthzDecision:
        self.authz_calls.append(
            {
                "user_id": user_id,
                "store_id": store_id,
                "permission": permission,
                "trace_id": trace_id,
            }
        )
        if self.authz_error is not None:
            raise self.authz_error
        if user_id in self.denied_users:
            return AuthzDecision(allowed=False, roles=[], store_id=store_id, user_id=user_id)
        if (user_id, store_id) in self.roles_by_user_store:
            roles = self.roles_by_user_store[(user_id, store_id)]
        elif self.strict_roles:
            return AuthzDecision(allowed=False, roles=[], store_id=store_id, user_id=user_id)
        else:
            roles = self.roles_by_store.get(store_id, ["STORE_ADMIN", "OPS"])
        return AuthzDecision(allowed=True, roles=list(roles), store_id=store_id, user_id=user_id)

    async def issue_delegation(
        self,
        *,
        user_jwt: str,
        store_id: str,
        run_id: str,
        trace_id: str,
    ) -> DelegationCredential:
        self.delegation_calls.append(
            {"store_id": store_id, "run_id": run_id, "trace_id": trace_id, "user_jwt": user_jwt}
        )
        if self.delegation_error is not None:
            raise self.delegation_error
        return DelegationCredential(
            delegation_token=self.delegation_token,
            token_type="Bearer",
            expires_at=self.expires_at,
            scope="tool:invoke",
        )

    async def invoke_tool(
        self,
        *,
        tool_name: str,
        args: dict[str, Any],
        run_id: str,
        step_id: str,
        call_id: str,
        idempotency_key: str,
        delegated_token: str,
        trace_id: str,
        timeout_seconds: float | None = None,
    ) -> ToolInvokeResult:
        call = {
            "tool_name": tool_name,
            "args": args,
            "run_id": run_id,
            "step_id": step_id,
            "call_id": call_id,
            "idempotency_key": idempotency_key,
            "delegated_token": delegated_token,
            "trace_id": trace_id,
            "timeout_seconds": timeout_seconds,
        }
        self.tool_calls.append(call)
        if self.tool_responder is not None:
            result = self.tool_responder(**call)
            if isinstance(result, ToolInvokeResult):
                return result
            if isinstance(result, dict):
                return ToolInvokeResult.model_validate(result)
        if tool_name in self.tool_results:
            return self.tool_results[tool_name]
        return ToolInvokeResult(status="OK", data={"tool": tool_name})

    async def cancel_approval(
        self,
        *,
        approval_id: str,
        run_id: str,
        delegated_token: str,
        trace_id: str,
        idempotency_key: str,
        reason: str = "run cancelled by user",
        timeout_seconds: float | None = None,
    ) -> ApprovalCancelResult:
        call = {
            "approval_id": approval_id,
            "run_id": run_id,
            "delegated_token": delegated_token,
            "trace_id": trace_id,
            "idempotency_key": idempotency_key,
            "reason": reason,
            "timeout_seconds": timeout_seconds,
        }
        self.approval_cancel_calls.append(call)
        if self.approval_cancel_responder is not None:
            result = self.approval_cancel_responder(**call)
            if isinstance(result, ApprovalCancelResult):
                return result
            if isinstance(result, Exception):
                raise result
        if self.approval_cancel_error is not None:
            raise self.approval_cancel_error
        if self.approval_cancel_result is not None:
            return self.approval_cancel_result
        return ApprovalCancelResult(approval_id=approval_id, status="CANCELLED", executed=False)

    async def create_eval_store(
        self,
        *,
        eval_run_id: str,
        store_name: str | None = None,
        seed_version: str | None = None,
        trace_id: str | None = None,
        timeout_seconds: float | None = None,
    ) -> dict[str, Any]:
        store_id = str(uuid.uuid4())
        call = {
            "store_id": store_id,
            "eval_run_id": eval_run_id,
            "store_name": store_name,
            "seed_version": seed_version,
            "trace_id": trace_id,
        }
        self.eval_stores.append(call)
        return {"storeId": store_id, "storeType": "EVAL", "evalRunId": eval_run_id}

    async def apply_eval_fixture(
        self,
        *,
        store_id: str,
        case_id: str,
        fixture: dict[str, Any],
        clock: str | None = None,
        trace_id: str | None = None,
        timeout_seconds: float | None = None,
    ) -> dict[str, Any]:
        self.eval_fixtures.append(
            {"store_id": store_id, "case_id": case_id, "fixture": fixture, "clock": clock, "trace_id": trace_id}
        )
        return {"storeId": store_id, "refMap": dict(self.eval_ref_map)}

    async def verify_eval(
        self,
        *,
        eval_run_id: str,
        case_id: str,
        repeat_no: int,
        store_id: str,
        ref_map: dict[str, str],
        expected: dict[str, Any],
        verifier: str,
        trace_id: str | None = None,
        timeout_seconds: float | None = None,
    ) -> dict[str, Any]:
        self.eval_verifications.append(
            {
                "eval_run_id": eval_run_id,
                "case_id": case_id,
                "repeat_no": repeat_no,
                "store_id": store_id,
                "ref_map": ref_map,
                "expected": expected,
                "verifier": verifier,
                "trace_id": trace_id,
            }
        )
        passed = bool(self.eval_verify_passed)
        checks = [dict(item) for item in self.eval_checks]
        for item in checks:
            if item.get("mandatory") and self.eval_failure_type and self.eval_failure_type.upper() in str(item.get("id", "")).upper():
                item["passed"] = False
        return {
            "passed": passed,
            "checks": checks,
            "failureType": None if passed else (self.eval_failure_type or "VERIFY_FAILED"),
        }

    async def cleanup_eval(
        self,
        *,
        store_id: str,
        eval_run_id: str | None = None,
        trace_id: str | None = None,
        timeout_seconds: float | None = None,
    ) -> dict[str, Any]:
        self.eval_cleanups.append(
            {"store_id": store_id, "eval_run_id": eval_run_id, "trace_id": trace_id}
        )
        return {"id": store_id, "status": "ARCHIVED", "traceId": trace_id}

    async def close(self) -> None:
        return None
