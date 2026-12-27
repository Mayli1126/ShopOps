"""Run creation, queries, cancel/resume, SSE serialization and trace (T21)."""
from __future__ import annotations

import hashlib
import json
from datetime import datetime
from typing import Any, Iterable
from uuid import UUID

from sqlalchemy import func, select, update
from sqlalchemy.orm import Session

from app.core.auth import AuthenticatedUser
from app.core.errors import AppError, ErrorCode
from app.core.ids import new_uuid7_str, normalize_uuid
from app.models.entities import (
    AgentCheckpoint,
    AgentModelCall,
    AgentRun,
    AgentRunCredential,
    AgentRunEvent,
    AgentRunWait,
    AgentToolCall,
)
from app.observability.redaction import redact_text, redact_value
from app.runtime.credentials import TokenCipher
from app.runtime.state_machine import TERMINAL_STATES, WAITING_STATES
from app.runtime.time_utils import isoformat_utc, to_db_utc, utc_now
from app.runtime.transitions import (
    append_event,
    get_latest_checkpoint,
    latest_state,
    lock_run,
    save_checkpoint,
    transition_run,
)
from app.schemas.runtime import ChatRequest, RunCreateRequest
from app.tools.java_client import AuthzDecision, JavaClientError, JavaInternalClient
from app.tools.registry import ToolRegistry

SYSTEM_PROMPT_VERSION = "shopops-agent-system-v1"


def _request_hash(payload: dict[str, Any]) -> str:
    canonical = json.dumps(payload, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def _initial_state(
    *,
    goal: str,
    execution_mode: str,
    roles: list[str],
    conversation_id: str | None,
    registry: ToolRegistry,
    model_name: str,
    idempotency_key: str,
    request_hash: str,
    user_id: str,
    store_id: str,
) -> dict[str, Any]:
    return {
        "goal": goal,
        "execution_mode": execution_mode,
        "roles": roles,
        "conversation_id": conversation_id,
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
        "last_tool_signature": None,
        "repeat_count": 0,
        "result_summary": None,
        "verifications": [],
        "model": model_name,
        "prompt_version": SYSTEM_PROMPT_VERSION,
        "harness_version": registry.harness_version,
        "request_idempotency_key": idempotency_key,
        "request_hash": request_hash,
        "user_id": user_id,
        "store_id": store_id,
    }


class RunAccessService:
    """Verifies owner or store membership through Java authz (final authority for business access)."""

    def __init__(self, java_client: JavaInternalClient | Any) -> None:
        self.java_client = java_client

    async def check_store(
        self, *, user: AuthenticatedUser, store_id: str, trace_id: str, permission: str | None = None
    ) -> AuthzDecision:
        try:
            decision = await self.java_client.check_authz(
                user_id=user.user_id,
                store_id=store_id,
                permission=permission,
                trace_id=trace_id,
            )
        except JavaClientError as exc:
            raise AppError(
                exc.code,
                exc.message,
                http_status=exc.http_status,
                stage=exc.stage,
            ) from exc
        if not decision.allowed:
            raise AppError(
                ErrorCode.CROSS_STORE_ACCESS,
                "user is not an active member of the store",
                stage="authz",
            )
        return decision

    async def ensure_run_access(
        self, *, run: AgentRun, user: AuthenticatedUser, trace_id: str
    ) -> list[str]:
        if run.user_id == user.user_id:
            return []
        decision = await self.check_store(
            user=user,
            store_id=run.store_id,
            trace_id=trace_id,
        )
        return decision.roles


class RunService:
    def __init__(
        self,
        *,
        settings: Any,
        registry: ToolRegistry,
        java_client: JavaInternalClient | Any,
        token_cipher: TokenCipher,
    ) -> None:
        self.settings = settings
        self.registry = registry
        self.java_client = java_client
        self.token_cipher = token_cipher
        self.access = RunAccessService(java_client)

    def _model_name(self) -> str:
        if getattr(self.settings, "model_name", None):
            return str(self.settings.model_name)
        provider = getattr(self.settings, "model_provider", "fake")
        return "fake-model" if provider == "fake" else "unknown-model"

    def _find_idempotent_run(
        self, session: Session, *, user_id: str, idempotency_key: str
    ) -> tuple[AgentRun, str] | None:
        rows = session.execute(
            select(AgentRun, AgentRunEvent)
            .join(AgentRunEvent, AgentRunEvent.run_id == AgentRun.id)
            .where(
                AgentRun.user_id == user_id,
                AgentRunEvent.event_type == "run.created",
                func.json_unquote(func.json_extract(AgentRunEvent.payload_json, "$.idempotency_key"))
                == idempotency_key,
            )
            .order_by(AgentRun.created_at.asc())
            .limit(1)
        ).all()
        if not rows:
            return None
        run, event = rows[0]
        payload = event.payload_json if isinstance(event.payload_json, dict) else {}
        return run, str(payload.get("request_hash") or "")

    async def create_run(
        self,
        session: Session,
        *,
        user: AuthenticatedUser,
        user_jwt: str,
        trace_id: str,
        idempotency_key: str,
        request: RunCreateRequest | ChatRequest,
    ) -> tuple[AgentRun, list[str]]:
        if not idempotency_key or len(idempotency_key) < 8 or len(idempotency_key) > 128:
            raise AppError(ErrorCode.VALIDATION_ERROR, "Idempotency-Key must be 8-128 characters", stage="idempotency")
        if isinstance(request, ChatRequest):
            goal = request.message
            execution_mode = "SINGLE"
            conversation_id = str(request.conversation_id) if request.conversation_id else None
            request_payload = {
                "endpoint": "chat",
                "store_id": str(request.store_id),
                "message": request.message,
                "conversation_id": conversation_id,
            }
        else:
            goal = request.goal
            execution_mode = request.execution_mode
            conversation_id = str(request.conversation_id) if request.conversation_id else None
            request_payload = {
                "endpoint": "runs",
                "store_id": str(request.store_id),
                "goal": request.goal,
                "conversation_id": conversation_id,
                "execution_mode": request.execution_mode,
            }
        request_hash = _request_hash(request_payload)
        existing = self._find_idempotent_run(session, user_id=user.user_id, idempotency_key=idempotency_key)
        if existing is not None:
            run, stored_hash = existing
            if stored_hash and stored_hash != request_hash:
                raise AppError(
                    ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Idempotency-Key was already used with a different request",
                    stage="idempotency",
                )
            state = latest_state(session, run.id)
            return run, list(state.get("roles") or [])

        store_id = str(request.store_id)
        decision = await self.access.check_store(
            user=user,
            store_id=store_id,
            trace_id=trace_id,
        )
        run_id = new_uuid7_str()
        try:
            credential = await self.java_client.issue_delegation(
                user_jwt=user_jwt,
                store_id=store_id,
                run_id=run_id,
                trace_id=trace_id,
            )
        except JavaClientError as exc:
            raise AppError(
                exc.code,
                exc.message,
                http_status=exc.http_status,
                stage=exc.stage,
            ) from exc

        now = utc_now()
        ciphertext = self.token_cipher.encrypt(credential.delegation_token)
        model_name = self._model_name()
        run = AgentRun(
            id=run_id,
            trace_id=trace_id,
            user_id=user.user_id,
            store_id=store_id,
            conversation_id=conversation_id,
            goal=goal,
            status="PENDING",
            current_node="created",
            progress=0,
            parent_run_id=None,
            agent_name=None,
            execution_mode=execution_mode,
            model=model_name,
            prompt_version=SYSTEM_PROMPT_VERSION,
            harness_version=self.registry.harness_version,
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
        credential_row = AgentRunCredential(
            id=new_uuid7_str(),
            run_id=run_id,
            token_ciphertext=ciphertext,
            token_expires_at=to_db_utc(credential.expires_at),
            created_at=now,
            updated_at=now,
        )
        session.add(run)
        session.add(credential_row)
        session.flush()
        append_event(
            session,
            run_id=run_id,
            event_type="run.created",
            payload={
                "status": "PENDING",
                "execution_mode": execution_mode,
                "idempotency_key": idempotency_key,
                "request_hash": request_hash,
            },
            occurred_at=now,
        )
        state = _initial_state(
            goal=goal,
            execution_mode=execution_mode,
            roles=decision.roles,
            conversation_id=conversation_id,
            registry=self.registry,
            model_name=model_name,
            idempotency_key=idempotency_key,
            request_hash=request_hash,
            user_id=user.user_id,
            store_id=store_id,
        )
        save_checkpoint(session, run_id=run_id, node="created", state=state)
        session.commit()
        session.refresh(run)
        return run, decision.roles

    def list_runs(
        self,
        session: Session,
        *,
        user_id: str,
        store_id: str | None,
        status: str | None,
        conversation_id: str | None,
        from_dt: datetime | None,
        to_dt: datetime | None,
        page: int,
        page_size: int,
        include_store_wide: bool = False,
    ) -> tuple[list[AgentRun], int]:
        conditions = []
        if store_id:
            if include_store_wide:
                conditions.append(AgentRun.store_id == store_id)
            else:
                conditions.append(AgentRun.store_id == store_id)
                conditions.append(AgentRun.user_id == user_id)
        else:
            conditions.append(AgentRun.user_id == user_id)
        if status:
            conditions.append(AgentRun.status == status)
        if conversation_id:
            conditions.append(AgentRun.conversation_id == conversation_id)
        if from_dt is not None:
            conditions.append(AgentRun.created_at >= to_db_utc(from_dt))
        if to_dt is not None:
            conditions.append(AgentRun.created_at <= to_db_utc(to_dt))
        total = session.execute(select(func.count()).select_from(AgentRun).where(*conditions)).scalar_one()
        rows = session.execute(
            select(AgentRun)
            .where(*conditions)
            .order_by(AgentRun.created_at.desc(), AgentRun.id.desc())
            .offset((page - 1) * page_size)
            .limit(page_size)
        ).scalars().all()
        return list(rows), int(total)

    def _approvals_for_run(self, session: Session, run_id: str) -> list[dict[str, Any]]:
        rows = session.execute(
            select(AgentToolCall)
            .where(AgentToolCall.run_id == run_id, AgentToolCall.approval_id.is_not(None))
            .order_by(AgentToolCall.created_at.asc())
        ).scalars().all()
        approvals: list[dict[str, Any]] = []
        seen: set[str] = set()
        for row in rows:
            approval_id = row.approval_id
            if not approval_id or approval_id in seen:
                continue
            seen.add(approval_id)
            tool = self.registry.get(row.tool_name)
            mode = tool.hitl_mode if tool and tool.hitl_mode in {"APPROVAL", "CONFIRMATION"} else "APPROVAL"
            action_type = (tool.action_type if tool and tool.action_type else row.tool_name)
            if row.status == "WAITING_HUMAN":
                status = "PENDING"
            elif row.status == "OK":
                status = "EXECUTED"
            elif row.status == "REJECTED":
                status = "REJECTED"
            elif row.status == "FAILED":
                status = "FAILED"
            else:
                status = row.status
            approvals.append(
                {
                    "approval_id": approval_id,
                    "approval_mode": mode,
                    "action_type": action_type,
                    "status": status,
                    "summary": tool.description if tool else row.tool_name,
                }
            )
        return approvals

    def run_detail(self, session: Session, run: AgentRun) -> dict[str, Any]:
        state = latest_state(session, run.id)
        return {
            "run_id": run.id,
            "trace_id": run.trace_id,
            "store_id": run.store_id,
            "user_id": run.user_id,
            "conversation_id": run.conversation_id,
            "goal": run.goal,
            "status": run.status,
            "execution_mode": run.execution_mode,
            "current_node": run.current_node,
            "progress": run.progress,
            "result_summary": state.get("result_summary"),
            "error_code": run.error_code,
            "error_message": run.error_message,
            "terminal_reason": run.terminal_reason,
            "model": run.model,
            "prompt_version": run.prompt_version,
            "harness_version": run.harness_version,
            "token_input": run.token_input,
            "token_output": run.token_output,
            "cost_microcents": run.cost_microcents,
            "approvals": self._approvals_for_run(session, run.id),
            "manual_takeover": run.status == "MANUAL" or bool(state.get("manual_takeover")),
            "created_at": isoformat_utc(run.created_at),
            "started_at": isoformat_utc(run.started_at),
            "finished_at": isoformat_utc(run.finished_at),
            "updated_at": isoformat_utc(run.updated_at),
        }

    def run_summary(self, run: AgentRun) -> dict[str, Any]:
        return {
            "run_id": run.id,
            "trace_id": run.trace_id,
            "store_id": run.store_id,
            "user_id": run.user_id,
            "conversation_id": run.conversation_id,
            "goal": run.goal,
            "status": run.status,
            "execution_mode": run.execution_mode,
            "current_node": run.current_node,
            "progress": run.progress,
            "parent_run_id": run.parent_run_id,
            "agent_name": run.agent_name,
            "terminal_reason": run.terminal_reason,
            "error_code": run.error_code,
            "error_message": run.error_message,
            "created_at": isoformat_utc(run.created_at),
            "started_at": isoformat_utc(run.started_at),
            "finished_at": isoformat_utc(run.finished_at),
        }

    def executed_actions(self, session: Session, run_id: str) -> list[dict[str, Any]]:
        rows = session.execute(
            select(AgentToolCall)
            .where(AgentToolCall.run_id == run_id, AgentToolCall.status == "OK")
            .order_by(AgentToolCall.created_at.asc())
        ).scalars().all()
        actions: list[dict[str, Any]] = []
        for row in rows:
            tool = self.registry.get(row.tool_name)
            if tool is None or tool.access_type != "write":
                continue
            resource_id: str | None = None
            if isinstance(row.args_json_redacted, dict):
                for key, value in row.args_json_redacted.items():
                    if key.endswith("_id") and isinstance(value, (str, int)):
                        resource_id = str(value)
                        break
            actions.append(
                {
                    "action_type": tool.action_type or tool.name,
                    "resource_id": resource_id,
                    "description": tool.description,
                }
            )
        return actions

    async def _cancel_remote_approval(
        self,
        session: Session,
        *,
        run: AgentRun,
        approval_id: str,
        trace_id: str,
    ) -> dict[str, Any]:
        """Best-effort Java PENDING approval/confirmation cancellation; never raises or leaks tokens."""
        idempotency_key = f"cancel:{run.id}:{approval_id}"
        result: dict[str, Any] = {
            "approval_id": approval_id,
            "idempotency_key": idempotency_key,
            "attempted": False,
            "status": "SKIPPED",
            "executed": False,
            "error_code": None,
            "http_status": None,
            "message": "",
            "recorded_at": isoformat_utc(utc_now()),
        }
        credential = session.execute(
            select(AgentRunCredential).where(AgentRunCredential.run_id == run.id)
        ).scalar_one_or_none()
        if credential is None:
            result.update(
                status="FAILED",
                error_code=ErrorCode.DELEGATION_EXPIRED.value,
                message="run delegation credential is missing",
            )
            return result
        try:
            delegated_token = self.token_cipher.decrypt(bytes(credential.token_ciphertext))
        except Exception:
            result.update(
                status="FAILED",
                error_code=ErrorCode.INTERNAL_ERROR.value,
                message="run delegation credential could not be decrypted",
            )
            return result
        result["attempted"] = True
        try:
            cancel_result = await self.java_client.cancel_approval(
                approval_id=approval_id,
                run_id=run.id,
                delegated_token=delegated_token,
                trace_id=trace_id,
                idempotency_key=idempotency_key,
                reason="run cancelled by user",
            )
        except JavaClientError as exc:
            result.update(
                status="FAILED",
                error_code=exc.code.value,
                http_status=exc.http_status,
                message=redact_text(exc.message or "approval cancel failed")[:300],
            )
            return result
        except Exception:
            result.update(
                status="FAILED",
                error_code=ErrorCode.INTERNAL_ERROR.value,
                message="approval cancel request failed",
            )
            return result
        status = getattr(cancel_result, "status", None) or "CANCELLED"
        executed = bool(getattr(cancel_result, "executed", False))
        result.update(
            status=str(status)[:64],
            executed=executed,
            http_status=200,
            message=(
                "approval already executed; local run still cancelled"
                if executed
                else "approval cancel request completed"
            ),
        )
        return result

    async def cancel_run(
        self,
        session: Session,
        run_id: str,
        *,
        trace_id: str | None = None,
    ) -> tuple[AgentRun, list[dict[str, Any]], str]:
        run = lock_run(session, run_id)
        if run is None:
            raise AppError(ErrorCode.NOT_FOUND, "run not found", stage="cancel")
        actions = self.executed_actions(session, run.id)
        if run.status == "CANCELLED":
            session.commit()
            return run, actions, "run was already cancelled"
        if run.status in TERMINAL_STATES:
            raise AppError(ErrorCode.STATE_CONFLICT, "terminal run cannot be cancelled", stage="cancel")
        state = latest_state(session, run.id)
        pending_approval = state.get("pending_approval")
        approval_id: str | None = None
        if isinstance(pending_approval, dict):
            candidate = pending_approval.get("approval_id")
            if isinstance(candidate, str) and candidate.strip():
                approval_id = candidate.strip()
        approval_cancel_result: dict[str, Any] | None = None
        if approval_id:
            approval_cancel_result = await self._cancel_remote_approval(
                session,
                run=run,
                approval_id=approval_id,
                trace_id=trace_id or run.trace_id,
            )
        now = utc_now()
        session.execute(
            update(AgentRunWait)
            .where(AgentRunWait.run_id == run.id, AgentRunWait.status == "WAITING")
            .values(status="CANCELLED", updated_at=now)
        )
        transition_run(
            session,
            run,
            "CANCELLED",
            payload={
                "trigger": "user_cancel",
                "executed_actions": actions,
                "unrollbackable_actions": actions,
                "approval_cancel_result": approval_cancel_result,
            },
            node="cancelled",
            terminal_reason="USER_CANCELLED",
            progress=run.progress,
            clear_lease=True,
            state={
                "pending_approval": None,
                "pending_wait": None,
                "waiting_tool_call": None,
                "resume_event": None,
                "approval_cancel_result": approval_cancel_result,
                "executed_actions": actions,
            },
        )
        session.commit()
        session.refresh(run)
        return run, actions, "run cancelled; already executed actions are not rolled back"

    async def resume_run(
        self,
        session: Session,
        *,
        run_id: str,
        user: AuthenticatedUser,
        trace_id: str,
    ) -> AgentRun:
        run = lock_run(session, run_id)
        if run is None:
            raise AppError(ErrorCode.NOT_FOUND, "run not found", stage="resume")
        await self.access.ensure_run_access(run=run, user=user, trace_id=trace_id)
        if run.status in TERMINAL_STATES:
            raise AppError(ErrorCode.STATE_CONFLICT, "terminal run cannot be resumed", stage="resume")
        if run.status in {"PENDING", "RUNNING", "RESUMING", "VERIFYING"}:
            session.commit()
            return run
        credential = session.execute(
            select(AgentRunCredential).where(AgentRunCredential.run_id == run.id)
        ).scalar_one_or_none()
        if credential is None or credential.token_expires_at <= utc_now():
            raise AppError(ErrorCode.DELEGATION_EXPIRED, "run delegation credential has expired", stage="resume")
        if run.status in WAITING_STATES:
            now = utc_now()
            session.execute(
                update(AgentRunWait)
                .where(AgentRunWait.run_id == run.id, AgentRunWait.status == "WAITING")
                .values(status="RESOLVED", resolved_at=now, updated_at=now)
            )
            state_update: dict[str, Any] = {"resume_event": {"event_type": "manual.resume", "source": "user"}}
            pending = latest_state(session, run.id).get("pending_approval")
            if pending:
                state_update["waiting_tool_call"] = pending
                state_update["pending_approval"] = None
            transition_run(
                session,
                run,
                "RESUMING",
                payload={"trigger": "manual_resume"},
                node="resuming",
                progress=run.progress,
                state=state_update,
                clear_lease=True,
            )
            session.commit()
            session.refresh(run)
            return run
        session.commit()
        return run

    def checkpoints(self, session: Session, run_id: str) -> list[dict[str, Any]]:
        rows = session.execute(
            select(AgentCheckpoint)
            .where(AgentCheckpoint.run_id == run_id)
            .order_by(AgentCheckpoint.version.asc())
        ).scalars().all()
        return [
            {
                "version": row.version,
                "node": row.node,
                "approval_id": row.approval_id,
                "wait_id": row.wait_id,
                "created_at": isoformat_utc(row.created_at),
            }
            for row in rows
        ]

    def trace(self, session: Session, run: AgentRun) -> dict[str, Any]:
        model_rows = session.execute(
            select(AgentModelCall)
            .where(AgentModelCall.run_id == run.id)
            .order_by(AgentModelCall.created_at.asc(), AgentModelCall.id.asc())
        ).scalars().all()
        tool_rows = session.execute(
            select(AgentToolCall)
            .where(AgentToolCall.run_id == run.id)
            .order_by(AgentToolCall.created_at.asc(), AgentToolCall.id.asc())
        ).scalars().all()
        state = latest_state(session, run.id)
        model_calls = [
            {
                "step_no": row.step_no,
                "agent_name": row.agent_name,
                "provider": row.provider,
                "model": row.model,
                "purpose": row.purpose,
                "prompt_version": row.prompt_version,
                "input_tokens": row.input_tokens,
                "output_tokens": row.output_tokens,
                "cost_microcents": row.cost_microcents,
                "latency_ms": row.latency_ms,
                "status": row.status,
                "error_code": row.error_code,
                "created_at": isoformat_utc(row.created_at),
            }
            for row in model_rows
        ]
        tool_calls = [
            {
                "step_no": row.step_no,
                "agent_name": row.agent_name,
                "tool_name": row.tool_name,
                "call_id": row.call_id,
                "args_hash": row.args_hash,
                "args_json_redacted": row.args_json_redacted,
                "result_json_redacted": row.result_json_redacted,
                "status": row.status,
                "error_code": row.error_code,
                "approval_id": row.approval_id,
                "duration_ms": row.duration_ms,
                "finished_at": isoformat_utc(row.finished_at),
                "created_at": isoformat_utc(row.created_at),
            }
            for row in tool_rows
        ]
        failures: list[dict[str, Any]] = []
        for row in model_rows:
            if row.status != "OK" and row.error_code:
                failures.append(
                    {"error_code": row.error_code, "stage": "model", "message": "model call failed"}
                )
        for row in tool_rows:
            if row.status in {"FAILED", "REJECTED"} and row.error_code:
                failures.append(
                    {"error_code": row.error_code, "stage": "tool", "message": "tool call failed"}
                )
        if run.error_code and not any(item["error_code"] == run.error_code for item in failures):
            failures.append(
                {
                    "error_code": run.error_code,
                    "stage": "run",
                    "message": "run terminated with error",
                }
            )
        verifications = state.get("verifications") if isinstance(state.get("verifications"), list) else []
        totals = {
            "input_tokens": int(sum(row.input_tokens for row in model_rows)),
            "output_tokens": int(sum(row.output_tokens for row in model_rows)),
            "cost_microcents": int(sum(row.cost_microcents for row in model_rows)),
            "latency_ms": int(sum(row.latency_ms for row in model_rows) + sum(row.duration_ms or 0 for row in tool_rows)),
        }
        return {
            "run_id": run.id,
            "trace_id": run.trace_id,
            "model_calls": model_calls,
            "tool_calls": tool_calls,
            "approvals": self._approvals_for_run(session, run.id),
            "verifications": [
                item for item in verifications if isinstance(item, dict) and "check_id" in item and "passed" in item
            ],
            "totals": totals,
            "failures": failures,
        }

    def sse_event_payload(self, event: AgentRunEvent) -> dict[str, Any]:
        created = event.created_at
        payload = event.payload_json if isinstance(event.payload_json, dict) else {}
        return {
            "seq": event.seq,
            "event_id": event.id,
            "event_type": event.event_type,
            "run_id": event.run_id,
            "occurred_at": isoformat_utc(created),
            "payload": payload,
        }
