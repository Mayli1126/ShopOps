"""MCP Server façade over Streamable HTTP JSON-RPC (T24 P1 strengthened).

Design notes / minimal gaps:
- tools/list and tools/call only expose Skill/role whitelisted tools and dispatch
  through ToolGateway -> Java internal APIs (never bypass Java).
- Every tools/call derives a deterministic run_id/call_id from MCP session/request
  identity + store/user + tool name + canonical arguments hash. Sequential or
  external retries replay the persisted AgentToolCall result instead of creating a
  second Approval/side effect; Java idempotency key remains run_id:call_id.
- Real AgentRun, encrypted AgentRunCredential, AgentRunWait and redacted
  AgentToolCall rows are persisted. HITL approval_id therefore links to a real
  persisted Run and can be canceled via existing run APIs or woken by the existing
  RuntimeEventConsumer (minimal McpResumeWorkflow handles resume without repeating
  the tool call or claiming business verification).
- Out of scope for this minimal P1: server-side streamable SSE session registry and
  synchronous push of resumed results; stateless MCP clients retry the same
  request id/session id to observe the resolved Run summary.
"""
from __future__ import annotations

import hashlib
import json
import uuid
from datetime import datetime, timedelta
from typing import Any, Literal
from uuid import UUID

from fastapi import APIRouter, Depends, Header, Request, Response
from fastapi.responses import JSONResponse, StreamingResponse
from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy import select
from sqlalchemy.orm import Session

from app import __version__
from app.api.deps import bearer_token_from_request, get_current_user
from app.core.auth import AuthenticatedUser
from app.core.errors import AppError, ErrorCode
from app.core.ids import new_uuid7_str
from app.models.entities import AgentRun, AgentRunCredential, AgentRunWait
from app.observability.redaction import redact_value
from app.policy.policy import canonical_args_hash
from app.runtime.credentials import TokenCipher, token_cipher_from_settings
from app.runtime.run_service import RunAccessService
from app.runtime.time_utils import to_db_utc, utc_now
from app.runtime.transitions import (
    append_event,
    latest_state,
    save_checkpoint,
    transition_run,
)
from app.tools.contracts import StoredToolCall, ToolGatewayResult
from app.tools.gateway import ToolGateway
from app.tools.java_client import JavaClientError
from app.tools.native import KnowledgeServiceRetriever, NativeToolExecutor
from app.tools.store import SessionToolCallStore

router = APIRouter(prefix="/api/agent", tags=["mcp"])
MCP_PROMPT_VERSION = "mcp-v1"


class JsonRpcRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    jsonrpc: Literal["2.0"]
    id: str | int | None = None
    method: str = Field(min_length=1)
    params: dict[str, Any] | None = None


def _jsonrpc_result(request_id: Any, result: Any) -> dict[str, Any]:
    return {"jsonrpc": "2.0", "id": request_id, "result": result}


def _jsonrpc_error(request_id: Any, code: int, message: str, data: Any | None = None) -> dict[str, Any]:
    payload: dict[str, Any] = {"code": code, "message": message}
    if data is not None:
        payload["data"] = data
    return {"jsonrpc": "2.0", "id": request_id, "error": payload}


def _trace_id(request: Request) -> str:
    return str(getattr(request.state, "trace_id", "") or "")


class McpServer:
    def __init__(self, request: Request) -> None:
        self.request = request
        self.state = request.app.state

    async def _authorize(self, user: AuthenticatedUser, store_id: UUID) -> list[str]:
        access = RunAccessService(self.state.java_client)
        decision = await access.check_store(
            user=user,
            store_id=str(store_id),
            trace_id=_trace_id(self.request),
        )
        return sorted({str(role).upper() for role in decision.roles})

    def _resolve_scope(self, roles: list[str], params: dict[str, Any] | None) -> tuple[list[str], dict[str, Any]]:
        params = params or {}
        skill = params.get("skill") or self.request.headers.get("x-mcp-skill")
        scope = params.get("mcp_scope") or params.get("scope") or self.request.headers.get("x-mcp-scope")
        if isinstance(scope, str):
            scope = [item.strip() for item in scope.split(",") if item.strip()]
        resolver = self.state.skill_resolver
        if skill and resolver.skill_registry.get(str(skill).strip().lower()) is None:
            raise AppError(ErrorCode.VALIDATION_ERROR, "unknown skill", stage="mcp")
        resolution = resolver.resolve(
            roles,
            domain=None if skill else "GENERAL",
            agent_name=str(skill).strip().lower() if skill else None,
            mcp_scope=scope,
        )
        return resolution.allowed_tools, dict(resolution)

    # ------------------------------------------------------- identity/persist
    def _session_identity(self, payload: JsonRpcRequest, params: dict[str, Any]) -> tuple[str, str]:
        header_sid = (
            self.request.headers.get("mcp-session-id")
            or self.request.headers.get("x-mcp-session-id")
            or ""
        )
        param_sid = params.get("session_id") or params.get("mcp_session_id") or ""
        session_id = str(header_sid or param_sid or "").strip()
        request_id = "none" if payload.id is None else str(payload.id)
        return session_id, request_id

    def _derive_ids(
        self,
        *,
        payload: JsonRpcRequest,
        params: dict[str, Any],
        user: AuthenticatedUser,
        store_id: UUID,
        tool_name: str,
        arguments: dict[str, Any],
    ) -> dict[str, str]:
        session_id, request_id = self._session_identity(payload, params)
        args_hash = canonical_args_hash(arguments)
        identity = (
            f"session={session_id}|request={request_id}|store={store_id}|user={user.user_id}"
            f"|tool={tool_name}|args_hash={args_hash}"
        )
        run_id = str(uuid.uuid5(uuid.NAMESPACE_URL, "shopops:mcp:run:" + identity))
        call_id = "mcp-" + str(uuid.uuid5(uuid.NAMESPACE_URL, "shopops:mcp:call:" + identity))
        return {
            "run_id": run_id,
            "call_id": call_id,
            "args_hash": args_hash,
            "request_key": hashlib.sha256(identity.encode("utf-8")).hexdigest(),
            "session_id": session_id,
            "request_id": request_id,
        }

    def _token_cipher(self) -> TokenCipher:
        cipher = getattr(self.state, "token_cipher", None)
        if isinstance(cipher, TokenCipher):
            return cipher
        return token_cipher_from_settings(self.state.settings)

    def _model_name(self) -> str:
        if getattr(self.state.settings, "model_name", None):
            return str(self.state.settings.model_name)
        return "fake-model" if getattr(self.state.settings, "model_provider", "fake") == "fake" else "unknown-model"

    def _initial_state(
        self,
        *,
        user: AuthenticatedUser,
        store_id: UUID,
        tool_name: str,
        call_id: str,
        request_key: str,
        args_hash: str,
        roles: list[str],
        allowed_tools: list[str],
        resolution: dict[str, Any],
    ) -> dict[str, Any]:
        return {
            "goal": f"mcp.tools/call:{tool_name}",
            "execution_mode": "SINGLE",
            "routing_reason": "mcp:tools/call",
            "workflow": "mcp",
            "roles": roles,
            "allowed_tools": allowed_tools,
            "injected_skills": resolution.get("injected_skills") or [],
            "skill_hitl_policy": resolution.get("hitl_policy") or {},
            "skill_prompt_refs": resolution.get("prompt_refs") or [],
            "skill_limits": resolution.get("limits") or {},
            "messages": [],
            "plan": [],
            "summary": "",
            "entity_ids": [],
            "pending_approval": None,
            "pending_wait": None,
            "waiting_tool_call": None,
            "resume_event": None,
            "step_count": 0,
            "tool_call_count": 0,
            "hitl_count": 0,
            "executed_actions": [],
            "proposed_actions": [],
            "last_tool_signature": None,
            "repeat_count": 0,
            "result_summary": None,
            "verifications": [],
            "workflow_step": 0,
            "model_analysis": None,
            "source": "mcp",
            "mcp_call": {
                "tool_name": tool_name,
                "call_id": call_id,
                "request_key": request_key,
                "args_hash": args_hash,
            },
            "prompt_version": MCP_PROMPT_VERSION,
            "harness_version": self.state.tool_registry.harness_version,
            "user_id": user.user_id,
            "store_id": str(store_id),
        }

    @staticmethod
    def _resolved_replay(
        stored: StoredToolCall,
        run: AgentRun | None,
        state: dict[str, Any],
    ) -> ToolGatewayResult:
        result = stored.recorded_result()
        if (
            stored.status != "WAITING_HUMAN"
            or run is None
            or run.status not in {"SUCCEEDED", "FAILED", "MANUAL", "CANCELLED"}
        ):
            return result
        summary = state.get("result_summary") if isinstance(state.get("result_summary"), dict) else {}
        outcome = str(summary.get("outcome") or "")
        content = str(summary.get("content") or "")
        if "REJECT" in outcome or "EXPIRED" in outcome or run.status == "CANCELLED":
            status: Any = "REJECTED"
        elif "EXECUTED" in outcome or "APPROVED" in outcome or "RESOLVED" in outcome:
            status = "OK"
        elif run.status == "SUCCEEDED":
            status = "OK"
        else:
            status = "FAILED"
        return ToolGatewayResult(
            status=status,
            data={
                "run_id": run.id,
                "run_status": run.status,
                "outcome": outcome,
                "content": content,
            },
            approval_id=stored.approval_id,
            message=content or "MCP approval resolved",
            replayed=True,
        )

    def _apply_result_to_run(
        self,
        session: Session,
        *,
        run: AgentRun,
        state: dict[str, Any],
        result: ToolGatewayResult,
        tool_name: str,
        call_id: str,
        approval_id: str | None,
        tool: Any,
    ) -> None:
        state = dict(state)
        state["workflow"] = "mcp"
        state["execution_mode"] = run.execution_mode
        state["routing_reason"] = state.get("routing_reason") or "mcp:tools/call"
        state["allowed_tools"] = list(state.get("allowed_tools") or [])
        state["mcp_call"] = {
            **(state.get("mcp_call") if isinstance(state.get("mcp_call"), dict) else {}),
            "tool_name": tool_name,
            "call_id": call_id,
        }
        if result.status == "WAITING_HUMAN":
            mode = tool.hitl_mode if tool is not None and tool.hitl_mode in {"APPROVAL", "CONFIRMATION"} else "APPROVAL"
            action_type = (tool.action_type if tool is not None and tool.action_type else tool_name)
            outcome = "MCP_WAITING_HUMAN"
            state["result_summary"] = {
                "workflow": "mcp",
                "outcome": outcome,
                "content": result.message or "waiting human",
                "tool_name": tool_name,
                "call_id": call_id,
                "approval_id": approval_id,
                "approval_mode": mode,
                "execution_mode": run.execution_mode,
                "routing_reason": state["routing_reason"],
            }
            if not approval_id:
                if run.status == "PENDING":
                    transition_run(
                        session, run, "RUNNING",
                        payload={"trigger": "mcp_tool_call", "tool_name": tool_name, "call_id": call_id},
                        node="mcp_running", state=state, progress=10, clear_lease=False,
                    )
                if run.status == "RUNNING":
                    transition_run(
                        session, run, "FAILED",
                        payload={"trigger": "mcp_hitl_missing_approval", "tool_name": tool_name, "call_id": call_id},
                        node="failed", state=state, terminal_reason="TOOL_FAILED",
                        error_code=ErrorCode.TOOL_FAILED.value,
                        error_message="tool returned WAITING_HUMAN without approval_id",
                        progress=100, clear_lease=True,
                    )
                return
            if run.status == "PENDING":
                transition_run(
                    session, run, "RUNNING",
                    payload={"trigger": "mcp_tool_call", "tool_name": tool_name, "call_id": call_id},
                    node="mcp_running", state=state, progress=10, clear_lease=False,
                )
            target = "WAITING_APPROVAL" if mode == "APPROVAL" else "WAITING_CONFIRMATION"
            now = utc_now()
            wait = session.execute(
                select(AgentRunWait)
                .where(
                    AgentRunWait.run_id == run.id,
                    AgentRunWait.correlation_key == approval_id,
                    AgentRunWait.status == "WAITING",
                )
                .limit(1)
            ).scalar_one_or_none()
            if wait is None:
                wait = AgentRunWait(
                    id=new_uuid7_str(),
                    run_id=run.id,
                    wait_type=mode,
                    event_type="approval.decided",
                    correlation_key=approval_id,
                    status="WAITING",
                    expires_at=now + timedelta(hours=int(getattr(self.state.settings, "approval_expiry_hours", 24))),
                    resolved_at=None,
                    created_at=now,
                    updated_at=now,
                )
                session.add(wait)
                session.flush()
            pending = {
                "tool_name": tool_name,
                "call_id": call_id,
                "action_type": action_type,
                "approval_id": approval_id,
                "wait_id": wait.id,
                "approval_mode": mode,
                "workflow": "mcp",
            }
            state["pending_approval"] = pending
            state["waiting_tool_call"] = pending
            state["pending_wait"] = {"wait_id": wait.id, "wait_type": mode}
            state["hitl_count"] = int(state.get("hitl_count") or 0) + 1
            if run.status == target:
                save_checkpoint(
                    session, run_id=run.id, node="mcp_waiting", state=state,
                    approval_id=approval_id, wait_id=wait.id,
                )
            elif run.status == "RUNNING":
                transition_run(
                    session, run, target,
                    payload={
                        "trigger": "hitl_required",
                        "workflow": "mcp",
                        "tool_name": tool_name,
                        "call_id": call_id,
                        "action_type": action_type,
                        "approval_id": approval_id,
                        "approval_mode": mode,
                        "source": "mcp",
                    },
                    node=f"mcp_{mode.lower()}_waiting",
                    state=state,
                    approval_id=approval_id,
                    wait_id=wait.id,
                    event_type="hitl.required",
                    progress=50,
                    clear_lease=True,
                )
            return

        is_ok = result.status == "OK"
        outcome = "MCP_TOOL_OK" if is_ok else "MCP_TOOL_REJECTED" if result.status == "REJECTED" else "MCP_TOOL_FAILED"
        state["result_summary"] = {
            "workflow": "mcp",
            "outcome": outcome,
            "content": result.message or ("tool call succeeded" if is_ok else "tool call failed"),
            "tool_name": tool_name,
            "call_id": call_id,
            "approval_id": approval_id,
            "execution_mode": run.execution_mode,
            "routing_reason": state["routing_reason"],
        }
        if run.status == "PENDING":
            transition_run(
                session, run, "RUNNING",
                payload={"trigger": "mcp_tool_call", "tool_name": tool_name, "call_id": call_id},
                node="mcp_running", state=state, progress=10, clear_lease=False,
            )
        if run.status == "RUNNING":
            if is_ok:
                transition_run(
                    session, run, "SUCCEEDED",
                    payload={"trigger": "mcp_tool_completed", "source": "mcp", "tool_name": tool_name, "call_id": call_id, "outcome": outcome},
                    node="completed", state=state, terminal_reason="TASK_COMPLETED", progress=100, clear_lease=True,
                )
            else:
                transition_run(
                    session, run, "FAILED",
                    payload={"trigger": "mcp_tool_failed", "source": "mcp", "tool_name": tool_name, "call_id": call_id, "outcome": outcome},
                    node="failed", state=state, terminal_reason="TOOL_FAILED",
                    error_code=result.error_code or ErrorCode.TOOL_FAILED.value,
                    error_message=result.message or "MCP tool call failed",
                    progress=100, clear_lease=True,
                )

    async def _execute_tool_call(
        self,
        *,
        payload: JsonRpcRequest,
        params: dict[str, Any],
        user: AuthenticatedUser,
        store_id: UUID,
        tool_name: str,
        arguments: dict[str, Any],
        allowed_tools: list[str],
        roles: list[str],
        resolution: dict[str, Any],
        trace_id: str,
    ) -> tuple[ToolGatewayResult, dict[str, str]]:
        ids = self._derive_ids(
            payload=payload, params=params, user=user, store_id=store_id,
            tool_name=tool_name, arguments=arguments,
        )
        run_id = ids["run_id"]
        call_id = ids["call_id"]
        session_factory = self.state.session_factory
        trace = trace_id or new_uuid7_str()

        # 1) Completed call replay: never re-delegate or re-invoke Java on retries.
        with session_factory() as session:
            store = SessionToolCallStore(session)
            existing = store.find_by_call(run_id, call_id)
            run = session.get(AgentRun, run_id)
            state = latest_state(session, run_id) if run is not None else {}
            if existing is not None and existing.args_hash != ids["args_hash"]:
                return (
                    ToolGatewayResult(
                        status="FAILED",
                        error_code=ErrorCode.IDEMPOTENCY_CONFLICT.value,
                        message="MCP call_id was already used with different arguments",
                    ),
                    ids,
                )
            if existing is not None and existing.result_json_redacted is not None and existing.status != "IN_PROGRESS":
                return self._resolved_replay(existing, run, state), ids
            existing_credential = session.execute(
                select(AgentRunCredential).where(AgentRunCredential.run_id == run_id)
            ).scalar_one_or_none()
            token: str | None = None
            expires_at: datetime | None = None
            if existing_credential is not None and existing_credential.token_expires_at > utc_now():
                try:
                    token = self._token_cipher().decrypt(existing_credential.token_ciphertext)
                    expires_at = existing_credential.token_expires_at
                except Exception:
                    token = None
                    expires_at = None

        ciphertext: bytes | None = None
        need_issue = token is None or expires_at is None
        if need_issue:
            try:
                credential = await self.state.java_client.issue_delegation(
                    user_jwt=bearer_token_from_request(self.request),
                    store_id=str(store_id),
                    run_id=run_id,
                    trace_id=trace,
                )
            except JavaClientError as exc:
                return (
                    ToolGatewayResult(
                        status="FAILED",
                        error_code=exc.code.value,
                        message="unable to issue run delegation credential",
                    ),
                    ids,
                )
            token = credential.delegation_token
            expires_at = to_db_utc(credential.expires_at)
            ciphertext = self._token_cipher().encrypt(token)

        # 2) Persist Run/Credential/Call and invoke ToolGateway atomically.
        with session_factory() as session:
            now = utc_now()
            run = session.get(AgentRun, run_id)
            state = latest_state(session, run_id) if run is not None else {}
            if run is None:
                state = self._initial_state(
                    user=user,
                    store_id=store_id,
                    tool_name=tool_name,
                    call_id=call_id,
                    request_key=ids["request_key"],
                    args_hash=ids["args_hash"],
                    roles=roles,
                    allowed_tools=allowed_tools,
                    resolution=resolution,
                )
                run = AgentRun(
                    id=run_id,
                    trace_id=trace,
                    user_id=user.user_id,
                    store_id=str(store_id),
                    conversation_id=None,
                    goal=f"mcp.tools/call:{tool_name}",
                    status="PENDING",
                    current_node="mcp_created",
                    progress=0,
                    parent_run_id=None,
                    agent_name="mcp",
                    execution_mode="SINGLE",
                    model=self._model_name(),
                    prompt_version=MCP_PROMPT_VERSION,
                    harness_version=self.state.tool_registry.harness_version,
                    terminal_reason=None,
                    error_code=None,
                    error_message=None,
                    token_input=0,
                    token_output=0,
                    cost_microcents=0,
                    started_at=None,
                    finished_at=None,
                    created_at=now,
                    updated_at=now,
                )
                session.add(run)
                session.flush()
                append_event(
                    session,
                    run_id=run_id,
                    event_type="run.created",
                    payload={
                        "status": "PENDING",
                        "source": "mcp",
                        "tool_name": tool_name,
                        "call_id": call_id,
                        "args_hash": ids["args_hash"],
                        "request_key": ids["request_key"],
                        "execution_mode": "SINGLE",
                    },
                    occurred_at=now,
                )
                save_checkpoint(session, run_id=run_id, node="mcp_created", state=state)
            else:
                state.setdefault("roles", roles)
                state.setdefault("allowed_tools", allowed_tools)
                state.setdefault("injected_skills", resolution.get("injected_skills") or [])
                state.setdefault("workflow", "mcp")
                state.setdefault("execution_mode", run.execution_mode)
                state.setdefault("routing_reason", "mcp:tools/call")
                state.setdefault("mcp_call", {})
                state["mcp_call"].update(
                    {"tool_name": tool_name, "call_id": call_id, "request_key": ids["request_key"], "args_hash": ids["args_hash"]}
                )
            if need_issue and ciphertext is not None:
                credential_row = session.execute(
                    select(AgentRunCredential).where(AgentRunCredential.run_id == run_id)
                ).scalar_one_or_none()
                if credential_row is None:
                    session.add(
                        AgentRunCredential(
                            id=new_uuid7_str(),
                            run_id=run_id,
                            token_ciphertext=ciphertext,
                            token_expires_at=expires_at,
                            created_at=now,
                            updated_at=now,
                        )
                    )
                else:
                    credential_row.token_ciphertext = ciphertext
                    credential_row.token_expires_at = expires_at
                    credential_row.updated_at = now
                session.flush()

            tool = self.state.tool_registry.get(tool_name)
            call_store = SessionToolCallStore(session)
            gateway = ToolGateway(
                registry=self.state.tool_registry,
                java_client=self.state.java_client,
                native_executor=NativeToolExecutor(
                    KnowledgeServiceRetriever(self.state.knowledge_service),
                    rag_default_top_k=int(getattr(self.state.settings, "rag_top_k", 8)),
                ),
                call_store=call_store,
            )
            result = await gateway.invoke(
                run_id=run_id,
                step_no=0,
                call_id=call_id,
                tool_name=tool_name,
                args=dict(arguments),
                delegated_token=token,
                caller_roles=roles,
                trace_id=trace,
                agent_name="mcp",
                store_id=str(store_id),
                user_id=user.user_id,
                credential_expires_at=expires_at,
                allowed_tools=allowed_tools,
                skill_context={
                    "injected_skills": resolution.get("injected_skills") or [],
                    "hitl_policy": resolution.get("hitl_policy") or {},
                },
                call_store=call_store,
            )
            self._apply_result_to_run(
                session,
                run=run,
                state=state,
                result=result,
                tool_name=tool_name,
                call_id=call_id,
                approval_id=result.approval_id,
                tool=tool,
            )
            session.commit()
            return result, ids

    # --------------------------------------------------------------- handle
    async def handle(
        self,
        payload: JsonRpcRequest,
        *,
        user: AuthenticatedUser,
        store_id: UUID,
    ) -> tuple[dict[str, Any] | None, int]:
        request_id = payload.id
        method = payload.method
        params = payload.params or {}
        if method == "notifications/initialized":
            return None, 202
        if method == "initialize":
            return (
                _jsonrpc_result(
                    request_id,
                    {
                        "protocolVersion": "2024-11-05",
                        "capabilities": {"tools": {}},
                        "serverInfo": {"name": "shopops-agent-mcp", "version": __version__},
                    },
                ),
                200,
            )
        if method == "ping":
            return _jsonrpc_result(request_id, {}), 200
        if method not in {"tools/list", "tools/call"}:
            return _jsonrpc_error(request_id, -32601, "method not found"), 200

        roles = await self._authorize(user, store_id)
        try:
            allowed_tools, resolution = self._resolve_scope(roles, params)
        except AppError as exc:
            return _jsonrpc_error(request_id, -32602, exc.message, {"error_code": exc.code.value}), 200
        allowed_set = set(allowed_tools)
        registry = self.state.tool_registry

        if method == "tools/list":
            tools = []
            for tool in registry.all_tools():
                if tool.name not in allowed_set:
                    continue
                tools.append(
                    {
                        "name": tool.name,
                        "description": tool.description,
                        "inputSchema": tool.input_schema,
                    }
                )
            return _jsonrpc_result(request_id, {"tools": tools}), 200

        # tools/call
        tool_name = params.get("name")
        arguments = params.get("arguments", {})
        if not isinstance(tool_name, str) or not tool_name.strip():
            return _jsonrpc_error(request_id, -32602, "tool name is required"), 200
        if not isinstance(arguments, dict):
            return _jsonrpc_error(request_id, -32602, "tool arguments must be an object"), 200
        if tool_name not in allowed_set:
            return _jsonrpc_error(request_id, -32602, "tool is not allowed by skill or role scope"), 200
        if registry.get(tool_name) is None:
            return _jsonrpc_error(request_id, -32602, "tool is not registered"), 200

        trace_id = _trace_id(self.request)
        result, ids = await self._execute_tool_call(
            payload=payload,
            params=params,
            user=user,
            store_id=store_id,
            tool_name=tool_name,
            arguments=dict(arguments),
            allowed_tools=allowed_tools,
            roles=roles,
            resolution=resolution,
            trace_id=trace_id,
        )
        if result.status == "FAILED" and not result.replayed and "issue run delegation credential" in result.message:
            return (
                _jsonrpc_error(
                    request_id,
                    -32000,
                    "unable to issue run delegation credential",
                    {"error_code": result.error_code},
                ),
                200,
            )
        structured = {
            "status": result.status,
            "data": redact_value(result.data),
            "error_code": result.error_code,
            "approval_id": result.approval_id,
            "message": result.message,
            "run_id": ids["run_id"],
            "call_id": ids["call_id"],
            "replayed": bool(result.replayed),
        }
        return (
            _jsonrpc_result(
                request_id,
                {
                    "content": [
                        {
                            "type": "text",
                            "text": json.dumps(structured, ensure_ascii=False, sort_keys=True),
                        }
                    ],
                    "structuredContent": structured,
                    "isError": result.status in {"FAILED", "REJECTED"},
                },
            ),
            200,
        )


@router.post("/mcp")
async def mcp_endpoint(
    request: Request,
    payload: JsonRpcRequest,
    user: AuthenticatedUser = Depends(get_current_user),
    store_id: UUID = Header(..., alias="X-Store-Id"),
):
    server = McpServer(request)
    response_payload, status_code = await server.handle(payload, user=user, store_id=store_id)
    if response_payload is None:
        return Response(status_code=status_code)
    accept = request.headers.get("accept", "")
    if "text/event-stream" in accept.lower():
        body = json.dumps(response_payload, ensure_ascii=False, separators=(",", ":"))
        event = f"event: message\ndata: {body}\n\n"

        async def stream():
            yield event

        return StreamingResponse(
            stream(),
            status_code=status_code,
            media_type="text/event-stream",
            headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
        )
    return JSONResponse(status_code=status_code, content=response_payload)
