"""Async HTTP client for Java internal APIs (T20).

Tokens/service secrets live only in request headers in server memory; this module
never logs headers or token values.
"""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime
from typing import Any
from urllib.parse import quote

import httpx

from app.core.errors import AppError, ErrorCode
from app.core.error_codes import ERROR_HTTP_STATUS
from app.runtime.time_utils import parse_iso_datetime
from app.tools.contracts import ToolInvokeResult


class JavaClientError(AppError):
    """Java internal API failure mapped to a stable ShopOps error code."""

    def __init__(
        self,
        code: ErrorCode | str,
        message: str,
        *,
        http_status: int | None = None,
        stage: str = "java_internal",
        retryable: bool = False,
    ) -> None:
        super().__init__(code, message, http_status=http_status, stage=stage)
        self.retryable = retryable


@dataclass(frozen=True)
class DelegationCredential:
    delegation_token: str
    token_type: str
    expires_at: datetime
    scope: str | None = None


@dataclass(frozen=True)
class AuthzDecision:
    allowed: bool
    roles: list[str]
    store_id: str | None = None
    user_id: str | None = None


@dataclass(frozen=True)
class ApprovalCancelResult:
    approval_id: str
    status: str
    executed: bool = False
    execution_result: dict[str, Any] | None = None


def _safe_message(body: Any) -> str:
    if isinstance(body, dict):
        message = body.get("message")
        if isinstance(message, str) and message.strip():
            return message.strip()[:300]
    return "java internal request failed"


def _known_code(value: Any) -> ErrorCode | None:
    if isinstance(value, str):
        try:
            return ErrorCode(value)
        except ValueError:
            return None
    return None


class JavaInternalClient:
    def __init__(
        self,
        *,
        base_url: str,
        service_token: str,
        timeout_seconds: float = 10.0,
        client: httpx.AsyncClient | None = None,
    ) -> None:
        self._base_url = base_url.rstrip("/")
        self._service_token = service_token
        self._timeout = httpx.Timeout(timeout_seconds)
        self._client = client
        self._owns_client = client is None

    def _get_client(self) -> httpx.AsyncClient:
        if self._client is None:
            self._client = httpx.AsyncClient(base_url=self._base_url, timeout=self._timeout)
        return self._client

    async def close(self) -> None:
        if self._owns_client and self._client is not None:
            await self._client.aclose()
            self._client = None

    def _headers(
        self,
        *,
        authorization: str | None = None,
        trace_id: str | None = None,
        agent_run_id: str | None = None,
        idempotency_key: str | None = None,
        json_body: bool = True,
    ) -> dict[str, str]:
        headers = {
            "X-Service-Token": self._service_token,
            "Accept": "application/json",
        }
        if json_body:
            headers["Content-Type"] = "application/json"
        if authorization:
            headers["Authorization"] = authorization
        if trace_id:
            headers["X-Trace-Id"] = trace_id
        if agent_run_id:
            headers["X-Agent-Run-Id"] = agent_run_id
        if idempotency_key:
            headers["Idempotency-Key"] = idempotency_key
        return headers

    def _status_default_code(self, status_code: int, operation: str) -> ErrorCode:
        if status_code == 400:
            return ErrorCode.VALIDATION_ERROR
        if status_code == 401:
            return ErrorCode.DELEGATION_EXPIRED if operation == "tools_invoke" else ErrorCode.UNAUTHORIZED
        if status_code == 403:
            return ErrorCode.FORBIDDEN
        if status_code == 404:
            return ErrorCode.TOOL_NOT_FOUND if operation == "tools_invoke" else ErrorCode.NOT_FOUND
        if status_code == 409:
            return ErrorCode.STATE_CONFLICT
        if status_code == 429:
            return ErrorCode.RATE_LIMITED
        if status_code == 502:
            return ErrorCode.TOOL_FAILED if operation == "tools_invoke" else ErrorCode.INTERNAL_ERROR
        if status_code == 504:
            return ErrorCode.TOOL_TIMEOUT if operation == "tools_invoke" else ErrorCode.INTERNAL_ERROR
        return ErrorCode.INTERNAL_ERROR

    def _parse_success(self, response: httpx.Response, operation: str) -> Any:
        try:
            body = response.json()
        except ValueError as exc:
            code = self._status_default_code(response.status_code, operation)
            if response.status_code >= 400 or operation == "tools_invoke":
                raise JavaClientError(code, "java internal response was not valid JSON", http_status=response.status_code) from exc
            raise JavaClientError(ErrorCode.INTERNAL_ERROR, "java internal response was not valid JSON", http_status=response.status_code) from exc
        if not isinstance(body, dict):
            raise JavaClientError(ErrorCode.INTERNAL_ERROR, "java internal response envelope invalid", http_status=response.status_code)
        envelope_code = _known_code(body.get("code"))
        if response.status_code >= 400 or body.get("code") != "OK":
            code = envelope_code or self._status_default_code(response.status_code, operation)
            raise JavaClientError(
                code,
                _safe_message(body),
                http_status=response.status_code,
                retryable=response.status_code in {429, 500, 502, 503, 504},
            )
        return body.get("data")

    async def check_authz(
        self,
        *,
        user_id: str,
        store_id: str,
        permission: str | None = None,
        trace_id: str | None = None,
        timeout_seconds: float | None = None,
    ) -> AuthzDecision:
        payload: dict[str, Any] = {"user_id": user_id, "store_id": store_id}
        if permission:
            payload["permission"] = permission
        client = self._get_client()
        try:
            response = await client.post(
                "/api/internal/authz/check",
                json=payload,
                headers=self._headers(trace_id=trace_id),
                timeout=timeout_seconds or self._timeout,
            )
        except httpx.TimeoutException as exc:
            raise JavaClientError(ErrorCode.INTERNAL_ERROR, "java authz check timed out", retryable=True) from exc
        except httpx.HTTPError as exc:
            raise JavaClientError(ErrorCode.INTERNAL_ERROR, "java authz check unavailable", retryable=True) from exc
        data = self._parse_success(response, "authz_check")
        if not isinstance(data, dict) or not isinstance(data.get("allowed"), bool):
            raise JavaClientError(ErrorCode.INTERNAL_ERROR, "java authz response invalid")
        roles = data.get("roles") if isinstance(data.get("roles"), list) else []
        return AuthzDecision(
            allowed=bool(data["allowed"]),
            roles=[str(role) for role in roles],
            store_id=str(data.get("store_id") or store_id),
            user_id=str(data.get("user_id") or user_id),
        )

    async def issue_delegation(
        self,
        *,
        user_jwt: str,
        store_id: str,
        run_id: str,
        trace_id: str,
        timeout_seconds: float | None = None,
    ) -> DelegationCredential:
        client = self._get_client()
        try:
            response = await client.post(
                "/api/internal/auth/delegation",
                json={"store_id": store_id, "run_id": run_id},
                headers=self._headers(
                    authorization=f"Bearer {user_jwt}",
                    trace_id=trace_id,
                ),
                timeout=timeout_seconds or self._timeout,
            )
        except httpx.TimeoutException as exc:
            raise JavaClientError(
                ErrorCode.INTERNAL_ERROR, "java delegation request timed out", retryable=True, stage="delegation"
            ) from exc
        except httpx.HTTPError as exc:
            raise JavaClientError(
                ErrorCode.INTERNAL_ERROR, "java delegation endpoint unavailable", retryable=True, stage="delegation"
            ) from exc
        data = self._parse_success(response, "delegation")
        if not isinstance(data, dict):
            raise JavaClientError(ErrorCode.INTERNAL_ERROR, "java delegation response invalid", stage="delegation")
        token = data.get("delegation_token")
        token_type = data.get("token_type")
        expires_raw = data.get("expires_at")
        if not isinstance(token, str) or not token.strip():
            raise JavaClientError(ErrorCode.INTERNAL_ERROR, "java delegation token missing", stage="delegation")
        if not isinstance(token_type, str) or not token_type.strip():
            token_type = "Bearer"
        if not isinstance(expires_raw, str):
            raise JavaClientError(ErrorCode.INTERNAL_ERROR, "java delegation expiry missing", stage="delegation")
        try:
            expires_at = parse_iso_datetime(expires_raw)
        except ValueError as exc:
            raise JavaClientError(ErrorCode.INTERNAL_ERROR, "java delegation expiry invalid", stage="delegation") from exc
        scope = data.get("scope") if isinstance(data.get("scope"), str) else None
        return DelegationCredential(
            delegation_token=token.strip(),
            token_type=token_type.strip(),
            expires_at=expires_at,
            scope=scope,
        )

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
        """Best-effort cancellation of a pending Java approval/confirmation."""
        client = self._get_client()
        path = f"/api/internal/approvals/{quote(approval_id, safe='')}/cancel"
        payload = {"reason": (reason or "run cancelled by user")[:512]}
        try:
            response = await client.post(
                path,
                json=payload,
                headers=self._headers(
                    authorization=f"Bearer {delegated_token}",
                    trace_id=trace_id,
                    agent_run_id=run_id,
                    idempotency_key=idempotency_key,
                ),
                timeout=timeout_seconds or self._timeout,
            )
        except httpx.TimeoutException as exc:
            raise JavaClientError(
                ErrorCode.INTERNAL_ERROR,
                "java approval cancel timed out",
                retryable=True,
                stage="approval_cancel",
            ) from exc
        except httpx.HTTPError as exc:
            raise JavaClientError(
                ErrorCode.INTERNAL_ERROR,
                "java approval cancel unavailable",
                retryable=True,
                stage="approval_cancel",
            ) from exc
        data = self._parse_success(response, "approval_cancel")
        if not isinstance(data, dict):
            raise JavaClientError(
                ErrorCode.INTERNAL_ERROR,
                "java approval cancel response invalid",
                stage="approval_cancel",
            )
        returned_id = data.get("approval_id")
        status = data.get("status")
        if not isinstance(returned_id, str) or not returned_id.strip() or not isinstance(status, str) or not status.strip():
            raise JavaClientError(
                ErrorCode.INTERNAL_ERROR,
                "java approval cancel response missing fields",
                stage="approval_cancel",
            )
        execution_result = data.get("execution_result")
        return ApprovalCancelResult(
            approval_id=returned_id.strip(),
            status=status.strip(),
            executed=bool(data.get("executed", False)),
            execution_result=dict(execution_result) if isinstance(execution_result, dict) else None,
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
        client = self._get_client()
        payload = {
            "tool_name": tool_name,
            "args": args,
            "run_id": run_id,
            "step_id": step_id,
            "call_id": call_id,
            "idempotency_key": idempotency_key,
        }
        try:
            response = await client.post(
                "/api/internal/tools/invoke",
                json=payload,
                headers=self._headers(
                    authorization=f"Bearer {delegated_token}",
                    trace_id=trace_id,
                    agent_run_id=run_id,
                ),
                timeout=timeout_seconds or self._timeout,
            )
        except httpx.TimeoutException as exc:
            raise JavaClientError(
                ErrorCode.TOOL_TIMEOUT, "tool invocation timed out", retryable=True, stage="tools_invoke"
            ) from exc
        except httpx.HTTPError as exc:
            raise JavaClientError(
                ErrorCode.TOOL_FAILED, "tool invocation failed", retryable=True, stage="tools_invoke"
            ) from exc
        data = self._parse_success(response, "tools_invoke")
        if not isinstance(data, dict):
            raise JavaClientError(ErrorCode.TOOL_FAILED, "tool invocation response invalid", stage="tools_invoke")
        try:
            result = ToolInvokeResult.model_validate(data)
        except Exception as exc:
            raise JavaClientError(ErrorCode.TOOL_FAILED, "tool invocation result invalid", stage="tools_invoke") from exc
        if result.status == "WAITING_HUMAN" and not result.approval_id:
            raise JavaClientError(
                ErrorCode.TOOL_FAILED,
                "WAITING_HUMAN result missing approval_id",
                stage="tools_invoke",
            )
        return result


    async def _post_internal(
        self,
        path: str,
        *,
        operation: str,
        payload: dict[str, Any] | None = None,
        trace_id: str | None = None,
        timeout_seconds: float | None = None,
    ) -> dict[str, Any]:
        client = self._get_client()
        try:
            response = await client.post(
                path,
                json=payload or {},
                headers=self._headers(trace_id=trace_id),
                timeout=timeout_seconds or self._timeout,
            )
        except httpx.TimeoutException as exc:
            raise JavaClientError(
                ErrorCode.INTERNAL_ERROR, f"java {operation} request timed out", retryable=True, stage=operation
            ) from exc
        except httpx.HTTPError as exc:
            raise JavaClientError(
                ErrorCode.INTERNAL_ERROR, f"java {operation} endpoint unavailable", retryable=True, stage=operation
            ) from exc
        data = self._parse_success(response, operation)
        if not isinstance(data, dict):
            raise JavaClientError(ErrorCode.INTERNAL_ERROR, f"java {operation} response invalid", stage=operation)
        return data

    async def create_eval_store(
        self,
        *,
        eval_run_id: str,
        store_name: str | None = None,
        seed_version: str | None = None,
        trace_id: str | None = None,
        timeout_seconds: float | None = None,
    ) -> dict[str, Any]:
        payload: dict[str, Any] = {"evalRunId": eval_run_id}
        if store_name:
            payload["storeName"] = store_name[:128]
        if seed_version:
            payload["seedVersion"] = seed_version[:58]
        data = await self._post_internal(
            "/api/internal/eval/stores",
            operation="eval_store_create",
            payload=payload,
            trace_id=trace_id,
            timeout_seconds=timeout_seconds,
        )
        if not isinstance(data.get("storeId"), str) or not data["storeId"].strip():
            raise JavaClientError(ErrorCode.INTERNAL_ERROR, "java eval store response missing storeId", stage="eval_store_create")
        return data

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
        payload: dict[str, Any] = {"storeId": store_id, "caseId": case_id, "fixture": fixture}
        if clock:
            payload["clock"] = clock
        data = await self._post_internal(
            "/api/internal/eval/fixtures",
            operation="eval_fixture_apply",
            payload=payload,
            trace_id=trace_id,
            timeout_seconds=timeout_seconds,
        )
        if not isinstance(data.get("refMap"), dict):
            raise JavaClientError(ErrorCode.INTERNAL_ERROR, "java eval fixture response missing refMap", stage="eval_fixture_apply")
        return data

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
        data = await self._post_internal(
            "/api/internal/eval/verify",
            operation="eval_verify",
            payload={
                "evalRunId": eval_run_id,
                "caseId": case_id,
                "repeatNo": repeat_no,
                "storeId": store_id,
                "refMap": ref_map,
                "expected": expected,
                "verifier": verifier,
            },
            trace_id=trace_id,
            timeout_seconds=timeout_seconds,
        )
        if not isinstance(data.get("passed"), bool) or not isinstance(data.get("checks"), list):
            raise JavaClientError(ErrorCode.INTERNAL_ERROR, "java eval verify response invalid", stage="eval_verify")
        return data

    async def cleanup_eval(
        self,
        *,
        store_id: str,
        eval_run_id: str | None = None,
        trace_id: str | None = None,
        timeout_seconds: float | None = None,
    ) -> dict[str, Any]:
        payload: dict[str, Any] = {"storeId": store_id}
        if eval_run_id:
            payload["evalRunId"] = eval_run_id
        return await self._post_internal(
            "/api/internal/eval/cleanup",
            operation="eval_cleanup",
            payload=payload,
            trace_id=trace_id,
            timeout_seconds=timeout_seconds,
        )


def create_java_client(settings: Any) -> JavaInternalClient:
    return JavaInternalClient(
        base_url=settings.java_internal_base_url,
        service_token=settings.service_token.get_secret_value(),
        timeout_seconds=settings.java_internal_timeout_seconds,
    )


__all__ = [
    "ApprovalCancelResult",
    "AuthzDecision",
    "DelegationCredential",
    "JavaClientError",
    "JavaInternalClient",
    "create_java_client",
    "ERROR_HTTP_STATUS",
]
