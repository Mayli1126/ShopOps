"""Tool Gateway: schema/identity validation, idempotency, policy precheck and dispatch."""
from __future__ import annotations

import asyncio
import json
from datetime import datetime
from typing import Any, Iterable

from app.core.error_codes import ERROR_HTTP_STATUS
from app.core.errors import ErrorCode
from app.core.ids import new_uuid7_str
from app.observability.redaction import redact_value
from app.policy.policy import (
    PolicyEngine,
    ToolPolicyError,
    canonical_args_hash,
)
from app.runtime.time_utils import utc_now
from app.tools.contracts import (
    StoredToolCall,
    ToolCallStore,
    ToolGatewayResult,
)
from app.tools.java_client import JavaClientError, JavaInternalClient
from app.tools.native import NativeToolContext, NativeToolExecutor
from app.tools.registry import ToolMetadata, ToolRegistry


def _redact_json(value: Any) -> Any:
    return redact_value(value)


def _result_payload(result: ToolGatewayResult) -> dict[str, Any]:
    return {
        "data": _redact_json(result.data),
        "error_code": result.error_code,
        "approval_id": result.approval_id,
        "message": result.message,
    }


class ToolGateway:
    """Single entry for model-initiated tool calls."""

    def __init__(
        self,
        *,
        registry: ToolRegistry,
        java_client: JavaInternalClient | Any,
        native_executor: NativeToolExecutor,
        policy: PolicyEngine | None = None,
        call_store: ToolCallStore | None = None,
    ) -> None:
        self.registry = registry
        self.java_client = java_client
        self.native_executor = native_executor
        self.policy = policy or PolicyEngine(registry)
        self.call_store = call_store

    def with_call_store(self, call_store: ToolCallStore | None) -> "ToolGateway":
        return ToolGateway(
            registry=self.registry,
            java_client=self.java_client,
            native_executor=self.native_executor,
            policy=self.policy,
            call_store=call_store,
        )

    async def invoke(
        self,
        *,
        run_id: str,
        step_no: int,
        call_id: str,
        tool_name: str,
        args: dict[str, Any],
        delegated_token: str | None,
        caller_roles: Iterable[str],
        trace_id: str,
        agent_name: str | None = None,
        store_id: str = "",
        user_id: str = "",
        credential_expires_at: datetime | None = None,
        domains: Iterable[str] | None = None,
        expert_allowlist: Iterable[str] | None = None,
        allowed_tools: Iterable[str] | None = None,
        skill_context: Any | None = None,
        call_store: ToolCallStore | None = None,
        delegation_run_id: str | None = None,
    ) -> ToolGatewayResult:
        store = call_store or self.call_store
        if not isinstance(call_id, str) or not call_id.strip() or len(call_id) > 91:
            return ToolGatewayResult(
                status="FAILED",
                error_code=ErrorCode.VALIDATION_ERROR.value,
                message="call_id is invalid",
            )
        if not isinstance(args, dict):
            args = {}
        args_hash = canonical_args_hash(args)
        idempotency_key = f"{run_id}:{call_id}"
        now = utc_now()

        existing = store.find_by_call(run_id, call_id) if store is not None else None
        if existing is not None:
            if existing.args_hash != args_hash:
                return ToolGatewayResult(
                    status="FAILED",
                    error_code=ErrorCode.IDEMPOTENCY_CONFLICT.value,
                    message="call_id was already used with different arguments",
                    replayed=True,
                )
            if existing.result_json_redacted is not None and existing.status != "IN_PROGRESS":
                return existing.recorded_result()

        started = utc_now()
        record_id = new_uuid7_str()
        redacted_args = _redact_json(args)
        buffered_mode = store is None
        record: StoredToolCall | None = None
        if store is not None:
            record = StoredToolCall(
                id=record_id,
                run_id=run_id,
                step_no=step_no,
                agent_name=agent_name,
                tool_name=tool_name,
                call_id=call_id,
                idempotency_key=idempotency_key,
                args_hash=args_hash,
                args_json_redacted=redacted_args,
                result_json_redacted=None,
                status="IN_PROGRESS",
                error_code=None,
                approval_id=None,
                duration_ms=None,
                finished_at=None,
                created_at=started,
                updated_at=started,
            )
            store.insert_call(record)

        async def finalize(result: ToolGatewayResult) -> ToolGatewayResult:
            finished = utc_now()
            elapsed = max(0, int((finished - started).total_seconds() * 1000))
            result.duration_ms = elapsed
            if store is not None:
                store.finish_call(
                    record_id,
                    status=result.status,
                    result_json_redacted=_result_payload(result),
                    error_code=result.error_code,
                    approval_id=result.approval_id,
                    duration_ms=elapsed,
                    finished_at=finished,
                    updated_at=finished,
                )
            return result

        tool: ToolMetadata | None = self.registry.get(tool_name)
        if tool is None:
            return await finalize(
                ToolGatewayResult(
                    status="FAILED",
                    error_code=ErrorCode.TOOL_NOT_FOUND.value,
                    message="tool is not registered",
                )
            )

        effective_allowed = allowed_tools
        if effective_allowed is None and skill_context is not None:
            if isinstance(skill_context, dict):
                effective_allowed = skill_context.get("allowed_tools")
            else:
                effective_allowed = getattr(skill_context, "allowed_tools", None)
        if effective_allowed is not None:
            allowed_set = {str(name) for name in effective_allowed}
            if tool.name not in allowed_set:
                return await finalize(
                    ToolGatewayResult(
                        status="REJECTED",
                        error_code=ErrorCode.FORBIDDEN.value,
                        message="tool is not allowed by the active skill scope",
                    )
                )

        effective_policy = self.policy
        if domains is not None or expert_allowlist is not None:
            effective_policy = PolicyEngine(
                self.registry,
                domains=domains if domains is not None else self.policy.domains,
                expert_allowlist=expert_allowlist if expert_allowlist is not None else self.policy.expert_allowlist,
            )
        decision = effective_policy.precheck(tool, args, caller_roles)
        if not decision.allowed:
            error_code = decision.code or ErrorCode.VALIDATION_ERROR
            status = "REJECTED" if error_code in {ErrorCode.FORBIDDEN, ErrorCode.CROSS_STORE_ACCESS} else "FAILED"
            return await finalize(
                ToolGatewayResult(
                    status=status,  # type: ignore[arg-type]
                    error_code=error_code.value,
                    message=decision.message or "tool call denied by policy",
                )
            )

        if credential_expires_at is not None and credential_expires_at <= utc_now() and tool.handler == "JAVA":
            return await finalize(
                ToolGatewayResult(
                    status="FAILED",
                    error_code=ErrorCode.DELEGATION_EXPIRED.value,
                    message="run delegation credential has expired",
                )
            )
        if tool.handler == "JAVA" and not delegated_token:
            return await finalize(
                ToolGatewayResult(
                    status="FAILED",
                    error_code=ErrorCode.DELEGATION_EXPIRED.value,
                    message="run delegation credential is unavailable",
                )
            )

        try:
            if tool.handler == "AGENT_NATIVE":
                if not self.native_executor.handles(tool.name):
                    result = ToolGatewayResult(
                        status="FAILED",
                        error_code=ErrorCode.TOOL_FAILED.value,
                        message="native tool handler unavailable",
                    )
                else:
                    ctx = NativeToolContext(
                        run_id=run_id,
                        store_id=store_id,
                        user_id=user_id,
                        trace_id=trace_id,
                        step_no=step_no,
                        agent_name=agent_name,
                    )
                    result = await self.native_executor.execute(tool.name, args, ctx)
            else:
                timeout_seconds = max(0.001, tool.timeout_ms / 1000.0)
                retry_policy = tool.retry_policy if isinstance(tool.retry_policy, dict) else {}
                is_read_retry = tool.access_type == "read" and str(retry_policy.get("mode") or "") == "READ_RETRY"
                max_retries = min(3, max(0, int(retry_policy.get("max_retries") or 0))) if is_read_retry else 0
                raw_retry_on = retry_policy.get("retry_on")
                retry_on = (
                    {str(item) for item in raw_retry_on}
                    if isinstance(raw_retry_on, list) and raw_retry_on
                    else {ErrorCode.TOOL_TIMEOUT.value, ErrorCode.TOOL_FAILED.value}
                )
                raw_backoff = retry_policy.get("backoff_ms")
                backoff_ms = [int(item) for item in raw_backoff] if isinstance(raw_backoff, list) else []

                attempt = 0
                while True:
                    try:
                        invoke_result = await self.java_client.invoke_tool(
                            tool_name=tool.name,
                            args=args,
                            run_id=delegation_run_id or run_id,
                            step_id=f"step-{step_no}",
                            call_id=call_id,
                            idempotency_key=idempotency_key,
                            delegated_token=delegated_token or "",
                            trace_id=trace_id,
                            timeout_seconds=timeout_seconds,
                        )
                    except JavaClientError as exc:
                        if (
                            is_read_retry
                            and attempt < max_retries
                            and exc.code.value in retry_on
                            and exc.code not in {
                                ErrorCode.FORBIDDEN,
                                ErrorCode.CROSS_STORE_ACCESS,
                                ErrorCode.DELEGATION_EXPIRED,
                                ErrorCode.VALIDATION_ERROR,
                                ErrorCode.NOT_FOUND,
                            }
                        ):
                            delay_ms = backoff_ms[min(attempt, len(backoff_ms) - 1)] if backoff_ms else 0
                            if delay_ms > 0:
                                await asyncio.sleep(min(delay_ms, 2000) / 1000.0)
                            attempt += 1
                            continue
                        raise
                    error_code_value = invoke_result.error_code
                    if error_code_value is not None:
                        try:
                            ErrorCode(error_code_value)
                        except ValueError:
                            error_code_value = (
                                ErrorCode.TOOL_FAILED.value
                                if invoke_result.status == "FAILED"
                                else ErrorCode.STATE_CONFLICT.value
                            )
                    if (
                        is_read_retry
                        and attempt < max_retries
                        and invoke_result.status == "FAILED"
                        and error_code_value in retry_on
                    ):
                        delay_ms = backoff_ms[min(attempt, len(backoff_ms) - 1)] if backoff_ms else 0
                        if delay_ms > 0:
                            await asyncio.sleep(min(delay_ms, 2000) / 1000.0)
                        attempt += 1
                        continue
                    result = ToolGatewayResult(
                        status=invoke_result.status,
                        data=dict(invoke_result.data or {}),
                        error_code=error_code_value,
                        approval_id=invoke_result.approval_id,
                        message=invoke_result.message,
                    )
                    break
        except JavaClientError as exc:
            status = "REJECTED" if exc.code in {ErrorCode.FORBIDDEN, ErrorCode.CROSS_STORE_ACCESS} else "FAILED"
            result = ToolGatewayResult(
                status=status,  # type: ignore[arg-type]
                error_code=exc.code.value,
                message=exc.message,
            )
        except ToolPolicyError as exc:
            result = ToolGatewayResult(
                status="FAILED",
                error_code=exc.code.value,
                message=exc.message,
            )
        except Exception:
            result = ToolGatewayResult(
                status="FAILED",
                error_code=ErrorCode.TOOL_FAILED.value,
                message="tool execution failed",
            )
        return await finalize(result)


__all__ = ["ToolGateway", "ToolGatewayResult", "ToolPolicyError", "ERROR_HTTP_STATUS", "json"]
