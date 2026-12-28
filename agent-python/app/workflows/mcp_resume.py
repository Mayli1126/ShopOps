"""Minimal DB-backed resume handling for MCP-created HITL runs.

MCP tools/call is synchronous over stateless HTTP JSON-RPC. When Java returns
WAITING_HUMAN, the MCP server persists a real AgentRun/AgentRunCredential and
AgentRunWait keyed by approval_id. Existing RuntimeEventConsumer wakes the Run;
this workflow closes the loop without repeating the tool call or side effect.
Full business-result verification remains the caller's responsibility because a
generic MCP façade has no per-domain read verifier. Cancellation is supported by
the existing run cancel API because the Run and waits are real persisted rows.
"""
from __future__ import annotations

from typing import Any

from sqlalchemy.orm import Session

from app.models.entities import AgentRun
from app.runtime.transitions import transition_run


class McpResumeWorkflow:
    def __init__(self, worker: Any) -> None:
        self.worker = worker

    async def run(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        delegated_token: str,
        credential: Any,
    ) -> None:
        state["workflow"] = "mcp"
        state["execution_mode"] = run.execution_mode
        state.setdefault("routing_reason", "mcp:tools/call")
        event = state.get("last_resume_event") if isinstance(state.get("last_resume_event"), dict) else {}
        event_type = str(event.get("event_type") or "")
        payload = event.get("payload") if isinstance(event.get("payload"), dict) else {}
        decision = str(payload.get("status") or payload.get("approval_status") or "").upper()
        tool_name = str((state.get("mcp_call") or {}).get("tool_name") or "") or None
        call_id = str((state.get("mcp_call") or {}).get("call_id") or "") or None
        target = "SUCCEEDED"
        outcome = "MCP_APPROVAL_RESOLVED"
        content = "MCP 审批事件已恢复，未重复执行原工具调用；请以业务资源状态为准。"
        terminal_reason = "TASK_COMPLETED"
        error_code = None
        if event_type == "approval.execution_failed":
            target = "FAILED"
            outcome = "MCP_APPROVAL_EXECUTION_FAILED"
            content = "MCP 审批动作执行失败，未确认业务成功，请人工核查业务资源状态。"
            terminal_reason = "TOOL_FAILED"
            error_code = str(payload.get("error_type") or "APPROVAL_EXECUTION_FAILED")
        elif decision in {"REJECTED", "REVISION_REQUESTED", "EXPIRED", "CANCELLED"} or event_type in {
            "approval.expired",
            "wait.expired",
        }:
            expired = decision == "EXPIRED" or event_type in {"approval.expired", "wait.expired"}
            outcome = "MCP_APPROVAL_EXPIRED" if expired else "MCP_APPROVAL_REJECTED"
            content = "MCP 审批/确认未通过或已过期，原动作未执行。"
        elif event_type == "manual.resume":
            target = "MANUAL"
            outcome = "MANUAL_TAKEOVER"
            content = "MCP 审批等待已人工恢复，未自动重复执行原动作，请人工确认业务状态。"
            terminal_reason = "MANUAL_TAKEOVER"
        elif event_type == "approval.executed":
            outcome = "MCP_APPROVAL_EXECUTED"
            content = "MCP 审批动作事件已执行；MCP 无业务读工具可自动验证，请以业务资源状态为准。"
        elif event_type == "approval.decided" and decision in {"APPROVED", "CONFIRMED"}:
            outcome = "MCP_APPROVAL_APPROVED"
            content = "MCP 审批决定已通过，未重复执行原工具调用；后续业务执行结果请以业务资源状态为准。"
        state["result_summary"] = {
            "workflow": "mcp",
            "outcome": outcome,
            "content": content,
            "execution_mode": run.execution_mode,
            "routing_reason": state.get("routing_reason"),
            "tool_name": tool_name,
            "call_id": call_id,
            "approval_id": payload.get("approval_id"),
            "status": target,
        }
        state.update(self.worker._lease_state())
        if run.status == "RUNNING" and target == "SUCCEEDED":
            transition_run(
                session,
                run,
                "VERIFYING",
                payload={"trigger": "mcp_resume_outcome", "outcome": outcome},
                node="verifying",
                state=state,
                progress=max(run.progress, 90),
                clear_lease=False,
            )
        if run.status == "VERIFYING" and target == "SUCCEEDED":
            transition_run(
                session,
                run,
                "SUCCEEDED",
                payload={"trigger": "mcp_resume_completed", "outcome": outcome},
                node="completed",
                state=state,
                terminal_reason=terminal_reason,
                progress=100,
                clear_lease=True,
            )
        elif run.status == "RUNNING" and target == "FAILED":
            transition_run(
                session,
                run,
                "FAILED",
                payload={"trigger": "mcp_resume_failed", "outcome": outcome},
                node="failed",
                state=state,
                terminal_reason=terminal_reason,
                error_code=error_code,
                error_message=content,
                progress=max(run.progress, 100),
                clear_lease=True,
            )
        elif run.status == "RUNNING" and target == "MANUAL":
            transition_run(
                session,
                run,
                "MANUAL",
                payload={"trigger": "mcp_resume_manual", "outcome": outcome},
                node="manual",
                state=state,
                terminal_reason=terminal_reason,
                error_code=error_code,
                error_message=content,
                progress=max(run.progress, 100),
                clear_lease=True,
            )
        session.commit()


__all__ = ["McpResumeWorkflow"]
