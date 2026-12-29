"""Shared deterministic workflow runtime for T24 business domain workflows."""
from __future__ import annotations

import hashlib
import json
import logging
import re
import uuid
from datetime import datetime, timedelta, timezone
from typing import Any

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.core.errors import ErrorCode
from app.core.ids import new_uuid7_str
from app.intent.entities import extract_entities
from app.model_gateway.contracts import ChatMessage, ModelCallMetadata, ModelRequest
from app.model_gateway.errors import ModelCallError
from app.models.entities import AgentRun, AgentRunWait
from app.policy.policy import canonical_args_hash
from app.observability.redaction import redact_value
from app.runtime.time_utils import utc_now
from app.runtime.transitions import append_event, save_checkpoint, transition_run
from app.tools.contracts import ToolGatewayResult
from app.tools.gateway import ToolGateway
from app.tools.store import SessionToolCallStore

logger = logging.getLogger("shopops.workflows.domain")

_UUID_RE = re.compile(r"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
_DATE_TOKEN_RE = re.compile(
    r"(20\d{2}-\d{2}-\d{2}(?:[T ]\d{2}:\d{2}(?::\d{2})?(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2})?)?)"
)


class WorkflowAborted(Exception):
    """Raised after a workflow has already moved a run to a wait or terminal state."""


def pick(data: Any, *keys: str, default: Any = None) -> Any:
    if isinstance(data, dict):
        for key in keys:
            if key in data and data[key] is not None:
                return data[key]
    return default


def value_text(value: Any) -> str:
    if value is None:
        return "-"
    if isinstance(value, (int, float, str, bool)):
        return str(value)
    return json.dumps(value, ensure_ascii=False, sort_keys=True, default=str)[:300]


def kv_text(pairs: list[tuple[str, Any]]) -> str:
    parts = [f"{label}：{value_text(value)}" for label, value in pairs if value is not None]
    return "；".join(parts)


def is_uuid_text(value: Any) -> bool:
    if not isinstance(value, str):
        return False
    try:
        uuid.UUID(value)
        return True
    except (ValueError, TypeError):
        return False


def safe_call_id(logical_id: str) -> str:
    raw = f"wf:{logical_id}"
    if len(raw) <= 91:
        return raw
    digest = hashlib.sha256(raw.encode("utf-8")).hexdigest()[:16]
    return f"wf:{logical_id[:60]}:{digest}"[:91]


def content_hash(content: str) -> str:
    return hashlib.sha256(content.encode("utf-8")).hexdigest()


def extract_int(source: str, patterns: tuple[str, ...], default: int | None = None) -> int | None:
    text = str(source or "")
    for label in patterns:
        match = re.search(
            rf"(?:{label})\s*(?:为|是|[:：=])?\s*([+-]?\d+)",
            text,
            re.I,
        )
        if match:
            try:
                return int(match.group(1))
            except ValueError:
                continue
    return default


def extract_float(source: str, patterns: tuple[str, ...], default: float | None = None) -> float | None:
    text = str(source or "")
    for label in patterns:
        match = re.search(
            rf"(?:{label})\s*(?:为|是|[:：=])?\s*([0-9]+(?:\.[0-9]+)?)",
            text,
            re.I,
        )
        if match:
            try:
                return float(match.group(1))
            except ValueError:
                continue
    return default


def extract_labeled_text(source: str, patterns: tuple[str, ...], default: str | None = None) -> str | None:
    text = str(source or "")
    for label in patterns:
        match = re.search(
            rf"(?:{label})\s*(?:为|是|[:：=])?\s*([^\n，,;；。]+)",
            text,
            re.I,
        )
        if match:
            value = match.group(1).strip().strip("\"'")
            if value:
                return value
    return default


def normalize_datetime_token(token: str) -> str | None:
    raw = str(token or "").strip()
    if not raw:
        return None
    candidate = raw.replace(" ", "T")
    try:
        if len(candidate) == 10:
            candidate = candidate + "T00:00:00+00:00"
        elif candidate.endswith("Z"):
            candidate = candidate[:-1] + "+00:00"
        elif re.search(r"[+-]\d{2}:?\d{2}$", candidate):
            if len(candidate) >= 6 and candidate[-5] not in "+-":
                candidate = candidate[:-2] + ":" + candidate[-2:]
        else:
            candidate = candidate + "+00:00"
        parsed = datetime.fromisoformat(candidate)
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=timezone.utc)
        parsed = parsed.astimezone(timezone.utc).replace(microsecond=0)
        return parsed.isoformat().replace("+00:00", "Z")
    except ValueError:
        return None


def extract_iso_datetime(source: str, patterns: tuple[str, ...], default: str | None = None) -> str | None:
    text = str(source or "")
    for label in patterns:
        match = re.search(
            rf"(?:{label})\s*(?:为|是|[:：=])?\s*"
            r"(20\d{2}-\d{2}-\d{2}(?:[T ]\d{2}:\d{2}(?::\d{2})?(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2})?)?)",
            text,
            re.I,
        )
        if match:
            normalized = normalize_datetime_token(match.group(1))
            if normalized:
                return normalized
    return default


def extract_time_range(source: str) -> tuple[str | None, str | None]:
    text = str(source or "")
    start = extract_iso_datetime(text, (r"开始时间", r"起始时间", r"起", r"from", r"start_at"))
    end = extract_iso_datetime(text, (r"结束时间", r"截止时间", r"止", r"to", r"end_at"))
    if start and end:
        return start, end
    tokens = [normalize_datetime_token(match.group(1)) for match in _DATE_TOKEN_RE.finditer(text)]
    tokens = [token for token in tokens if token]
    if not start and len(tokens) >= 1:
        start = tokens[0]
    if not end and len(tokens) >= 2:
        end = tokens[1]
    return start, end


def extract_datetime_tokens(source: str) -> list[str]:
    tokens = [normalize_datetime_token(match.group(1)) for match in _DATE_TOKEN_RE.finditer(str(source or ""))]
    return [token for token in tokens if token]


def extract_labeled_uuid(source: str, patterns: tuple[str, ...]) -> str | None:
    text = str(source or "")
    for label in patterns:
        match = re.search(rf"(?:{label})\s*[:：#=]?\s*({_UUID_RE.pattern})", text, re.I)
        if match:
            return match.group(1).lower()
    return None


def extract_json_payload(source: str) -> dict[str, Any] | None:
    text = str(source or "")
    decoder = json.JSONDecoder()
    for index, char in enumerate(text):
        if char != "{":
            continue
        try:
            parsed, _ = decoder.raw_decode(text[index:])
        except (json.JSONDecodeError, ValueError):
            continue
        if isinstance(parsed, dict):
            return parsed
    return None


def recursive_get(data: Any, keys: tuple[str, ...], default: Any = None, *, depth: int = 4) -> Any:
    if depth < 0 or data is None:
        return default
    if isinstance(data, dict):
        for key in keys:
            if key in data and data[key] is not None:
                return data[key]
        for container in (
            "data", "anomaly", "ticket", "context", "order", "product", "campaign",
            "coupon", "activity", "result", "summary", "batch", "item", "items",
            "evidence", "details", "meta", "metrics", "verification", "order_detail",
        ):
            nested = data.get(container)
            if isinstance(nested, (dict, list)):
                found = recursive_get(nested, keys, default=None, depth=depth - 1)
                if found is not None:
                    return found
        return default
    if isinstance(data, list):
        for item in data[:10]:
            found = recursive_get(item, keys, default=None, depth=depth - 1)
            if found is not None:
                return found
    return default


def extract_list(data: Any, keys: tuple[str, ...]) -> list[Any]:
    value = recursive_get(data, keys)
    if isinstance(value, list):
        return value
    return []


def collect_uuid_values(data: Any, *, exclude_keys: tuple[str, ...] = ()) -> set[str]:
    """Recursively collect UUID string values from payload fields except excluded keys."""

    excluded = {key.lower() for key in exclude_keys}
    found: set[str] = set()
    if isinstance(data, dict):
        for key, value in data.items():
            if str(key).lower() in excluded:
                continue
            found.update(collect_uuid_values(value, exclude_keys=exclude_keys))
    elif isinstance(data, list):
        for item in data:
            found.update(collect_uuid_values(item, exclude_keys=exclude_keys))
    elif isinstance(data, str) and is_uuid_text(data.strip()):
        found.add(data.strip().lower())
    return found


def first_uuid_text(text: str, *, exclude: set[str] | None = None) -> str | None:
    excluded = {str(item).lower() for item in (exclude or set())}
    for match in _UUID_RE.finditer(str(text or "")):
        candidate = match.group(0).lower()
        if candidate in excluded:
            continue
        return candidate
    return None


class BusinessWorkflow:
    """Base deterministic workflow with Skill injection, tool trace, model analysis and HITL resume."""

    workflow_name = ""
    skill_id = ""
    state_key = ""
    domain = ""

    def __init__(self, worker: Any) -> None:
        self.worker = worker
        self.settings = worker.settings
        self.roles: list[str] = []
        self.delegated_token: str = ""
        self.credential: Any = None
        self.gateway: ToolGateway | None = None

    # ------------------------------------------------------------- lifecycle
    async def run(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        delegated_token: str,
        credential: Any,
    ) -> None:
        self.roles = [str(role).upper() for role in state.get("roles") or []]
        self.delegated_token = delegated_token
        self.credential = credential
        self.gateway = ToolGateway(
            registry=self.worker.registry,
            java_client=self.worker.java_client,
            native_executor=self.worker.native_executor,
            call_store=SessionToolCallStore(session),
        )
        try:
            await self._run_inner(session, run, state)
        except WorkflowAborted:
            return

    async def _run_inner(self, session: Session, run: AgentRun, state: dict[str, Any]) -> None:
        state["workflow"] = self.workflow_name
        state["execution_mode"] = run.execution_mode
        state.setdefault("routing_reason", f"workflow:{self.workflow_name}")
        wf = state.setdefault(self.state_key, {})
        wf.setdefault("tool_results", [])
        wf.setdefault("stage", "INIT")
        if not isinstance(state.get("executed_actions"), list):
            state["executed_actions"] = []
        if not isinstance(state.get("entities"), dict):
            state["entities"] = {}
        goal_entities = extract_entities(run.goal)
        for key, value in goal_entities.items():
            state["entities"].setdefault(key, value)
        entities_ids = state.setdefault("entity_ids", [])
        if isinstance(entities_ids, list):
            for value in (state["entities"].get("uuids") or []):
                if isinstance(value, str) and is_uuid_text(value) and value not in entities_ids:
                    entities_ids.append(value)
        stage = str(wf.get("stage") or "")
        if stage.startswith("WAITING"):
            self._apply_skill(session, run, state, record_event=False)
            await self._handle_resume(session, run, state)
            return
        self._apply_skill(session, run, state, record_event=True)
        self._save_progress(session, run, state, node="start")
        await self.execute_new(session, run, state)

    # ------------------------------------------------------- abstract hooks
    async def execute_new(self, session: Session, run: AgentRun, state: dict[str, Any]) -> None:
        raise NotImplementedError

    async def verify_after_resume(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        pending: dict[str, Any],
        event: dict[str, Any],
    ) -> None:
        raise NotImplementedError

    # ------------------------------------------------------------- skills/meta
    def _apply_skill(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        record_event: bool,
    ) -> None:
        resolution = self.worker.skill_resolver.resolve(
            self.roles,
            domain=self.domain,
            agent_name=self.skill_id,
            mcp_scope=state.get("mcp_scope"),
        )
        state["injected_skills"] = resolution.injected_skills
        state["allowed_tools"] = resolution.allowed_tools
        state["skill_hitl_policy"] = resolution.hitl_policy
        state["skill_prompt_refs"] = resolution.prompt_refs
        state["skill_limits"] = resolution.limits
        wf = state.setdefault(self.state_key, {})
        wf["injected_skills"] = resolution.injected_skills
        wf["allowed_tools"] = resolution.allowed_tools
        if record_event:
            append_event(
                session,
                run_id=run.id,
                event_type="agent.step",
                payload={
                    "stage": "skill_resolved",
                    "workflow": self.workflow_name,
                    "injected_skills": resolution.injected_skills,
                    "allowed_tools": resolution.allowed_tools,
                    "execution_mode": run.execution_mode,
                    "routing_reason": state.get("routing_reason"),
                },
            )

    def _save_progress(self, session: Session, run: AgentRun, state: dict[str, Any], *, node: str) -> None:
        self.worker._heartbeat(session, run, state)
        save_checkpoint(
            session,
            run_id=run.id,
            node=f"{self.workflow_name}:{node}"[:128],
            state=state,
        )
        session.commit()

    def _record_verification(
        self, state: dict[str, Any], check_id: str, passed: bool, evidence: dict[str, Any]
    ) -> None:
        verifications = state.get("verifications")
        if not isinstance(verifications, list):
            verifications = []
        verifications.append({"check_id": check_id, "passed": bool(passed), "evidence": redact_value(evidence)})
        state["verifications"] = verifications

    # ------------------------------------------------------------ model analysis
    async def _model_analyze(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        purpose: str,
        facts: Any,
        allow_handoff: bool = False,
    ) -> dict[str, Any]:
        wf = state.setdefault(self.state_key, {})
        step = int(state.get("step_count") or 0)
        prompt_version = f"{self.skill_id}-v1"
        payload = {
            "workflow": self.workflow_name,
            "goal": run.goal,
            "entities": state.get("entities") or {},
            "facts": redact_value(facts),
        }
        system_prompt = (
            "你是 ShopOps 运营工作流分析助手。当前输入是执行前计划/辅助分析阶段可见的已知事实与参数，"
            "可能尚未调用工具、没有工具返回或执行回执，这是正常情况；不得仅因尚未执行、缺少工具回执或无法确认动作已发生而设置 needs_human=true，"
            "也不要中断后续正常的流程/人工审批（HITL）。仅基于提供的事实与工具证据输出 JSON 对象，"
            "不得编造数值、订单/商品状态、审批结果或政策依据；普通信息不足或不确定性请写入 risk_notes 并继续按工作流执行。"
            "只有在存在明确的安全/权限/政策冲突或已有证据冲突且无法安全继续时，才可将 needs_human 设为 true（由工作流策略决定是否接管）。"
            "输出 JSON：{\"summary\":\"...\",\"recommended_actions\":[\"...\"],\"risk_notes\":[\"...\"],"
            "\"needs_human\":false}。"
        )
        request = ModelRequest(
            run_id=run.id,
            step_no=step,
            purpose=purpose,
            prompt_version=prompt_version,
            messages=[
                ChatMessage(role="system", content=system_prompt),
                ChatMessage(
                    role="user",
                    content=json.dumps(payload, ensure_ascii=False, sort_keys=True, default=str)[:12000],
                ),
            ],
            tools=[],
        )
        try:
            response = await self.worker.model_gateway.complete(request)
        except ModelCallError as exc:
            metadata = exc.metadata
            if metadata is None:
                provider = getattr(self.worker.model_gateway.provider, "name", "unknown")
                model = getattr(self.worker.model_gateway.provider, "model_name", "unknown") or "unknown"
                metadata = ModelCallMetadata(
                    provider=str(provider),
                    model=str(model),
                    purpose=purpose,
                    step_no=step,
                    prompt_version=prompt_version,
                    status="FAILED",
                    error_code=exc.code.value,
                )
            self.worker._record_model_call(
                session, run, step_no=step, metadata=metadata, agent_name=run.agent_name or self.workflow_name
            )
            state["step_count"] = step + 1
            analysis: dict[str, Any] = {
                "structured": False,
                "fallback": "deterministic",
                "error_code": exc.code.value,
            }
            self._store_model_analysis(state, wf, analysis, record_event=False)
            self._check_model_budget(session, run, state)
            self._save_progress(session, run, state, node="model_analysis")
            return analysis
        except Exception as exc:  # defensive: advisory planning must not fabricate or crash
            logger.warning("workflow model analysis degraded: %s", type(exc).__name__)
            analysis = {"structured": False, "fallback": "deterministic", "error_code": ErrorCode.MODEL_FAILED.value}
            self._store_model_analysis(state, wf, analysis, record_event=False)
            self._save_progress(session, run, state, node="model_analysis")
            return analysis

        self.worker._record_model_call(
            session, run, step_no=step, metadata=response.metadata, agent_name=run.agent_name or self.workflow_name
        )
        state["step_count"] = step + 1
        parsed: dict[str, Any] | None = None
        if isinstance(response.structured_output, dict):
            parsed = dict(response.structured_output)
        else:
            content = str(response.content or "").strip()
            if content.startswith("```"):
                lines = content.splitlines()
                if lines and lines[0].strip().startswith("```"):
                    lines = lines[1:]
                if lines and lines[-1].strip() == "```":
                    lines = lines[:-1]
                content = "\n".join(lines).strip()
            try:
                candidate = json.loads(content)
                if isinstance(candidate, dict):
                    parsed = candidate
            except (json.JSONDecodeError, ValueError):
                parsed = None
        if parsed is None:
            analysis = {"structured": False, "fallback": "deterministic"}
        else:
            summary = parsed.get("summary")
            recommendations = parsed.get("recommended_actions")
            risk_notes = parsed.get("risk_notes")
            risk_note_items = [str(item)[:200] for item in risk_notes[:10]] if isinstance(risk_notes, list) else []
            summary_text = str(summary)[:1000] if summary is not None else ""
            model_needs_human = parsed.get("needs_human") is True
            if model_needs_human and not allow_handoff:
                advisory_note = (
                    f"模型分析建议人工复核（已记录为风险，不中断工作流）：{summary_text}"
                    if summary_text
                    else "模型分析建议人工复核（已记录为风险，不中断工作流）。"
                )
                advisory_note = advisory_note[:200]
                if advisory_note not in risk_note_items:
                    risk_note_items = (risk_note_items + [advisory_note])[:10]
            analysis = {
                "structured": True,
                "summary": summary_text,
                "recommended_actions": [str(item)[:200] for item in recommendations[:10]]
                if isinstance(recommendations, list)
                else [],
                "risk_notes": risk_note_items,
                "needs_human": bool(model_needs_human and allow_handoff),
            }
            if model_needs_human and not allow_handoff:
                analysis["handoff_suppressed"] = True
        self._store_model_analysis(state, wf, analysis, record_event=True)
        self._check_model_budget(session, run, state)
        self._save_progress(session, run, state, node="model_analysis")
        return analysis

    def _store_model_analysis(
        self,
        state: dict[str, Any],
        wf: dict[str, Any],
        analysis: dict[str, Any],
        *,
        record_event: bool,
    ) -> None:
        state["model_analysis"] = analysis
        history = state.setdefault("model_analysis_history", [])
        if isinstance(history, list):
            history.append(analysis)
        wf["model_analysis"] = analysis
        if record_event:
            # Event emission needs session/run; deferred lightweight state marker is enough for trace.
            wf["model_analysis_recorded"] = True

    def _check_model_budget(self, session: Session, run: AgentRun, state: dict[str, Any]) -> None:
        if run.token_input + run.token_output > int(self.settings.agent_max_tokens) or run.cost_microcents > int(
            self.settings.agent_max_cost_microcents
        ):
            state["result_summary"] = {
                "workflow": self.workflow_name,
                "outcome": "BUDGET_EXCEEDED",
                "content": "模型预算已超出上限，已终止自动处理。",
            }
            self.worker._fail(
                session,
                run,
                state,
                terminal_reason="BUDGET_EXCEEDED",
                error_code=ErrorCode.INTERNAL_ERROR.value,
                message="run exceeded token or cost budget",
            )
            raise WorkflowAborted()

    async def _apply_model_handoff(
        self, session: Session, run: AgentRun, state: dict[str, Any], analysis: dict[str, Any]
    ) -> None:
        if analysis.get("needs_human") is True:
            summary = str(analysis.get("summary") or "").strip()
            message = summary or "模型分析建议人工复核，已转人工处理，未执行任何写操作。"
            if not message.endswith(("。", ".", "！", "!")):
                message += "。"
            await self._finish_manual(
                session,
                run,
                state,
                outcome="MODEL_HANDOFF",
                message=message,
                error_code=None,
                transfer_reason="model_requested_human",
            )
            raise WorkflowAborted()

    def _emit_model_analysis_event(
        self, session: Session, run: AgentRun, state: dict[str, Any]
    ) -> None:
        analysis = state.get("model_analysis")
        if not isinstance(analysis, dict) or not analysis.get("structured"):
            return
        append_event(
            session,
            run_id=run.id,
            event_type="agent.step",
            payload={
                "stage": "model_analysis",
                "workflow": self.workflow_name,
                "structured": True,
                "summary": str(analysis.get("summary") or "")[:500],
                "needs_human": bool(analysis.get("needs_human")),
            },
        )

    # ------------------------------------------------------------- tool calls
    async def _invoke_tool(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        logical_id: str,
        tool_name: str,
        args: dict[str, Any],
    ) -> ToolGatewayResult:
        assert self.gateway is not None
        tool_call_count = int(state.get("tool_call_count") or 0)
        if tool_call_count >= int(self.settings.agent_max_tool_calls):
            state["result_summary"] = {
                "workflow": self.workflow_name,
                "outcome": "BUDGET_EXCEEDED",
                "content": "工具调用次数已达上限，已停止自动处理。",
            }
            self.worker._fail(
                session,
                run,
                state,
                terminal_reason="BUDGET_EXCEEDED",
                error_code=ErrorCode.INTERNAL_ERROR.value,
                message="run exceeded agent_max_tool_calls",
            )
            raise WorkflowAborted()
        call_id = safe_call_id(logical_id)
        step_no = int(state.get("workflow_step") or 0)
        state["workflow_step"] = step_no + 1
        tool = self.worker.registry.get(tool_name)
        args_hash = canonical_args_hash(args)
        append_event(
            session,
            run_id=run.id,
            event_type="tool.call",
            payload={
                "step_no": step_no,
                "call_id": call_id,
                "tool_name": tool_name,
                "args_hash": args_hash,
                "access_type": tool.access_type if tool else None,
                "workflow": self.workflow_name,
            },
        )
        self.worker._heartbeat(session, run, state)
        result = await self.gateway.invoke(
            run_id=run.id,
            step_no=step_no,
            call_id=call_id,
            tool_name=tool_name,
            args=args,
            delegated_token=self.delegated_token,
            caller_roles=self.roles,
            trace_id=run.trace_id,
            agent_name=run.agent_name or self.workflow_name,
            store_id=run.store_id,
            user_id=run.user_id,
            credential_expires_at=getattr(self.credential, "token_expires_at", None),
            allowed_tools=state.get("allowed_tools"),
            call_store=SessionToolCallStore(session),
        )
        state["tool_call_count"] = tool_call_count + 1
        wf = state.setdefault(self.state_key, {})
        wf.setdefault("tool_results", []).append(
            {
                "logical_id": logical_id,
                "call_id": call_id,
                "tool_name": tool_name,
                "status": result.status,
                "error_code": result.error_code,
                "approval_id": result.approval_id,
                "duration_ms": result.duration_ms,
            }
        )
        trace = state.setdefault("tool_trace", [])
        if isinstance(trace, list):
            trace.append(
                {
                    "tool_name": tool_name,
                    "call_id": call_id,
                    "status": result.status,
                    "error_code": result.error_code,
                    "approval_id": result.approval_id,
                }
            )
        append_event(
            session,
            run_id=run.id,
            event_type="tool.result",
            payload={
                "step_no": step_no,
                "call_id": call_id,
                "tool_name": tool_name,
                "status": result.status,
                "error_code": result.error_code,
                "approval_id": result.approval_id,
                "duration_ms": result.duration_ms,
                "workflow": self.workflow_name,
            },
        )
        if result.status == "OK" and tool is not None and tool.access_type == "write":
            executed = state.setdefault("executed_actions", [])
            if isinstance(executed, list):
                executed.append(
                    {
                        "action_type": tool.action_type or tool.name,
                        "tool_name": tool.name,
                        "call_id": call_id,
                    }
                )
        self._save_progress(session, run, state, node=f"tool_{tool_name}")
        if result.error_code == ErrorCode.DELEGATION_EXPIRED.value:
            self.worker._fail(
                session,
                run,
                state,
                terminal_reason="DELEGATION_EXPIRED",
                error_code=ErrorCode.DELEGATION_EXPIRED.value,
                message="run delegation credential expired during tool call",
            )
            raise WorkflowAborted()
        return result

    async def _invoke_write(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        logical_id: str,
        tool_name: str,
        args: dict[str, Any],
        stage: str,
        action_type: str | None = None,
        verify: dict[str, Any] | None = None,
    ) -> ToolGatewayResult:
        allowed = {str(name) for name in state.get("allowed_tools") or []}
        if tool_name not in allowed:
            await self._finish_manual(
                session,
                run,
                state,
                outcome="PERMISSION_DENIED",
                message="当前角色或 Skill 范围不允许执行该写操作，未提交任何提案或执行请求。",
                error_code=ErrorCode.FORBIDDEN.value,
                transfer_reason="write_tool_not_allowed",
            )
            raise WorkflowAborted()
        tool = self.worker.registry.get(tool_name)
        mode = tool.hitl_mode if tool is not None else "NONE"
        effective_action = action_type or (tool.action_type if tool is not None else None) or tool_name
        result = await self._invoke_tool(
            session,
            run,
            state,
            logical_id=logical_id,
            tool_name=tool_name,
            args=args,
        )
        if result.status == "WAITING_HUMAN":
            approval_id = result.approval_id
            if not approval_id:
                await self._finish_manual(
                    session,
                    run,
                    state,
                    outcome="HITL_FAILED",
                    message="工具返回需要人工处理但缺少审批标识，未重复提案，已转人工处理。",
                    error_code=ErrorCode.TOOL_FAILED.value,
                    transfer_reason="missing_approval_id",
                )
                raise WorkflowAborted()
            pending = {
                "tool_name": tool_name,
                "call_id": safe_call_id(logical_id),
                "action_type": effective_action,
                "approval_id": approval_id,
                "approval_mode": mode if mode != "NONE" else "APPROVAL",
                "args": redact_value(args),
                "stage": stage,
            }
            if verify:
                pending["verify"] = verify
            wf = state.setdefault(self.state_key, {})
            wf["pending_action"] = pending
            wf["stage"] = stage
            proposals = state.setdefault("proposed_actions", [])
            if isinstance(proposals, list):
                proposals.append(
                    {
                        "tool_name": tool_name,
                        "action_type": effective_action,
                        "approval_id": approval_id,
                        "mode": pending["approval_mode"],
                    }
                )
            await self._enter_wait(
                session,
                run,
                state,
                tool_name=tool_name,
                call_id=pending["call_id"],
                action_type=effective_action,
                approval_id=approval_id,
                mode=pending["approval_mode"],
                stage=stage,
            )
            raise WorkflowAborted()
        if result.status == "REJECTED":
            await self._finish_manual(
                session,
                run,
                state,
                outcome="PERMISSION_DENIED",
                message="写操作被拒绝（权限或策略限制），未执行任何写操作。",
                error_code=result.error_code or ErrorCode.FORBIDDEN.value,
                transfer_reason="write_rejected",
            )
            raise WorkflowAborted()
        if result.status != "OK":
            code = result.error_code or ErrorCode.TOOL_FAILED.value
            outcome = "TOOL_TIMEOUT" if code == ErrorCode.TOOL_TIMEOUT.value else "WRITE_FAILED"
            await self._finish_manual(
                session,
                run,
                state,
                outcome=outcome,
                message="写操作请求未成功，未确认执行，请人工核实后处理。",
                error_code=code,
                transfer_reason="write_failed",
            )
            raise WorkflowAborted()
        return result

    async def _enter_wait(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        tool_name: str,
        call_id: str,
        action_type: str | None,
        approval_id: str,
        mode: str,
        stage: str,
    ) -> None:
        hitl_count = int(state.get("hitl_count") or 0) + 1
        state["hitl_count"] = hitl_count
        if hitl_count > int(self.settings.agent_max_hitl_requests):
            state["result_summary"] = {
                "workflow": self.workflow_name,
                "outcome": "HITL_LIMIT",
                "content": "审批/确认次数已达上限，已转人工处理。",
            }
            self.worker._fail(
                session,
                run,
                state,
                terminal_reason="MANUAL_TAKEOVER",
                error_code=None,
                message="run exceeded agent_max_hitl_requests",
                target_status="MANUAL",
            )
            raise WorkflowAborted()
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
                expires_at=now + timedelta(hours=int(self.settings.approval_expiry_hours)),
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
        }
        state["pending_approval"] = pending
        state["waiting_tool_call"] = pending
        state["pending_wait"] = {"wait_id": wait.id, "wait_type": mode}
        wf = state.setdefault(self.state_key, {})
        wf["stage"] = stage
        if isinstance(wf.get("pending_action"), dict):
            wf["pending_action"]["wait_id"] = wait.id
            wf["pending_action"]["approval_id"] = approval_id
        target = "WAITING_APPROVAL" if mode == "APPROVAL" else "WAITING_CONFIRMATION"
        self.worker._heartbeat(session, run, state)
        transition_run(
            session,
            run,
            target,
            payload={
                "trigger": "hitl_required",
                "workflow": self.workflow_name,
                "tool_name": tool_name,
                "call_id": call_id,
                "action_type": action_type,
                "approval_id": approval_id,
                "approval_mode": mode,
                "stage": stage,
            },
            node=stage.lower(),
            state=state,
            approval_id=approval_id,
            wait_id=wait.id,
            event_type="hitl.required",
            progress=max(run.progress, 50),
            clear_lease=True,
        )
        session.commit()
        raise WorkflowAborted()

    # ------------------------------------------------------------- RAG helpers
    async def _retrieve_knowledge(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        logical_prefix: str,
        tool_name: str,
        query: str,
    ) -> tuple[ToolGatewayResult, list[dict[str, Any]], bool, bool]:
        digest = hashlib.sha256(query.encode("utf-8")).hexdigest()[:10]
        top_k = max(1, int(getattr(self.settings, "rag_rerank_top_n", 5)))
        result = await self._invoke_tool(
            session,
            run,
            state,
            logical_id=f"{logical_prefix}:{digest}",
            tool_name=tool_name,
            args={"query": query[:500], "top_k": top_k},
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            return result, [], False, False
        data = result.data
        raw_items = data.get("items") if isinstance(data.get("items"), list) else []
        items = [dict(item) for item in raw_items if isinstance(item, dict)]
        conflict = bool(data.get("conflict") or data.get("conflicts") or any(item.get("conflict") for item in items))
        no_answer = bool(data.get("no_answer")) or not items
        if items:
            state["citations"] = items
            state.setdefault(self.state_key, {})["citations"] = items
        return result, items, no_answer, conflict

    @staticmethod
    def _citation_footer(items: list[dict[str, Any]]) -> str:
        refs: list[str] = []
        for index, item in enumerate(items[:5], start=1):
            chunk_id = item.get("chunk_id")
            version = item.get("version") or item.get("document_version")
            title = item.get("title") or item.get("document_id") or "知识文档"
            if chunk_id:
                refs.append(f"[{index}] {title}（{version or '-'}，chunk {chunk_id}）")
        if not refs:
            return ""
        return "\n\n参考依据：" + "；".join(refs)

    # ---------------------------------------------------------- resume paths
    async def _handle_resume(self, session: Session, run: AgentRun, state: dict[str, Any]) -> None:
        wf = state.setdefault(self.state_key, {})
        pending = wf.get("pending_action") if isinstance(wf.get("pending_action"), dict) else {}
        event = state.get("last_resume_event") if isinstance(state.get("last_resume_event"), dict) else {}
        event_type = str(event.get("event_type") or "")
        payload = event.get("payload") if isinstance(event.get("payload"), dict) else {}
        decision = str(payload.get("status") or "").upper()
        action_type = str(pending.get("action_type") or "ACTION")
        mode = str(pending.get("approval_mode") or "APPROVAL")
        if event_type == "approval.execution_failed":
            self._record_verification(
                state,
                f"{self.workflow_name}_resume_verified",
                False,
                {"approval_id": pending.get("approval_id"), "event_type": event_type, "status": "EXECUTION_FAILED"},
            )
            wf["stage"] = "RESUME_DONE"
            await self._finish_manual(
                session,
                run,
                state,
                outcome=f"{action_type}_EXECUTION_FAILED",
                message="审批动作执行失败，未确认成功，请人工核查业务状态后处理。",
                error_code=str(payload.get("error_type") or ErrorCode.APPROVAL_EXECUTION_FAILED.value),
                transfer_reason="approval_execution_failed",
            )
            return
        rejected_decisions = {"REJECTED", "REVISION_REQUESTED", "EXPIRED", "CANCELLED"}
        if (
            decision in rejected_decisions
            or event_type in {"approval.expired", "wait.expired"}
            or str(payload.get("approval_status") or "").upper() in rejected_decisions
        ):
            expired = decision == "EXPIRED" or event_type in {"approval.expired", "wait.expired"}
            suffix = "EXPIRED" if expired else "REJECTED"
            label = "确认" if mode == "CONFIRMATION" else "审批"
            if decision == "REVISION_REQUESTED":
                reason = f"{label}要求修改，当前动作未执行。"
            elif expired:
                reason = f"{label}已过期或超时，当前动作未执行。"
            else:
                reason = f"{label}未通过，当前动作未执行。"
            self._record_verification(
                state,
                f"{self.workflow_name}_resume_verified",
                False,
                {"approval_id": pending.get("approval_id"), "decision": decision or event_type},
            )
            wf["stage"] = "RESUME_DONE"
            await self._finish_success(
                session,
                run,
                state,
                outcome=f"{action_type}_{suffix}",
                content=reason,
            )
            return
        if event_type == "manual.resume":
            wf["stage"] = "RESUME_DONE"
            await self._finish_manual(
                session,
                run,
                state,
                outcome="MANUAL_TAKEOVER",
                message="人工恢复，未自动重复执行原动作，请人工确认业务状态。",
                error_code=None,
                transfer_reason="manual_resume",
            )
            return
        await self.verify_after_resume(session, run, state, pending, event)

    # ------------------------------------------------------------- failure UI
    async def _finish_tool_failure(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        result: ToolGatewayResult,
        what: str,
    ) -> None:
        code = str(result.error_code or ErrorCode.TOOL_FAILED.value)
        if code in {ErrorCode.NOT_FOUND.value, ErrorCode.TOOL_NOT_FOUND.value}:
            await self._finish_success(
                session,
                run,
                state,
                outcome="NOT_FOUND",
                content=f"未查询到对应的{what}，请核对编号或权限后重试。",
            )
            return
        if code in {
            ErrorCode.FORBIDDEN.value,
            ErrorCode.UNAUTHORIZED.value,
            ErrorCode.CROSS_STORE_ACCESS.value,
        }:
            await self._finish_manual(
                session,
                run,
                state,
                outcome="PERMISSION_DENIED",
                message=f"当前账号无权访问该{what}，已转人工处理，未执行任何写操作。",
                error_code=code,
                transfer_reason=f"forbidden:{what}",
            )
            return
        if code == ErrorCode.TOOL_TIMEOUT.value:
            await self._finish_manual(
                session,
                run,
                state,
                outcome="TOOL_TIMEOUT",
                message=f"查询{what}超时，未编造结果，已转人工处理。",
                error_code=code,
                transfer_reason=f"tool_timeout:{what}",
            )
            return
        await self._finish_manual(
            session,
            run,
            state,
            outcome="TOOL_FAILED",
            message=f"查询{what}失败（{code}），未编造结果，已转人工处理。",
            error_code=code,
            transfer_reason=f"tool_failed:{what}",
        )

    async def _finish_clarification(
        self, session: Session, run: AgentRun, state: dict[str, Any], content: str, *, outcome: str = "CLARIFICATION"
    ) -> None:
        await self._finish_success(session, run, state, outcome=outcome, content=content)

    # -------------------------------------------------------------- terminals
    async def _finish_success(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        outcome: str,
        content: str,
        action: str | None = None,
        verification: dict[str, Any] | None = None,
        citations: list[dict[str, Any]] | None = None,
        terminal_reason: str = "TASK_COMPLETED",
    ) -> None:
        if run.status in {"SUCCEEDED", "FAILED", "MANUAL", "CANCELLED"}:
            return
        wf = state.setdefault(self.state_key, {})
        if verification:
            self._record_verification(
                state,
                f"{self.workflow_name}_outcome",
                bool(verification.get("verified")),
                verification,
            )
        wf["outcome"] = outcome
        wf["result_content"] = content
        state["result_summary"] = {
            "workflow": self.workflow_name,
            "outcome": outcome,
            "content": content,
            "action": action,
            "execution_mode": run.execution_mode,
            "routing_reason": state.get("execution_routing_reason") or state.get("routing_reason"),
            "confidence": state.get("routing_confidence", state.get("confidence")),
            "domains": state.get("routing_domains", state.get("domains")),
            "injected_skills": state.get("injected_skills") or [],
            "allowed_tools": state.get("allowed_tools") or [],
            "entities": state.get("entities") or {},
            "verification": verification or {},
            "citations": citations or state.get("citations") or [],
            "model_analysis": state.get("model_analysis"),
            "tool_results": list(wf.get("tool_results") or []),
            "tool_trace": list(state.get("tool_trace") or []),
            "steps": state.get("step_count"),
            "tool_calls": state.get("tool_call_count"),
        }
        self._emit_model_analysis_event(session, run, state)
        state.update(self.worker._lease_state())
        if run.status == "RUNNING":
            transition_run(
                session,
                run,
                "VERIFYING",
                payload={"trigger": f"{self.workflow_name}_outcome", "outcome": outcome},
                node="verifying",
                state=state,
                progress=max(run.progress, 90),
                clear_lease=False,
            )
        if run.status == "VERIFYING":
            transition_run(
                session,
                run,
                "SUCCEEDED",
                payload={"trigger": f"{self.workflow_name}_verified", "outcome": outcome},
                node="completed",
                state=state,
                terminal_reason=terminal_reason,
                progress=100,
                clear_lease=True,
            )
        session.commit()

    async def _finish_manual(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        outcome: str,
        message: str,
        error_code: str | None = None,
        transfer_reason: str = "manual_handoff",
        terminal_reason: str = "MANUAL_TAKEOVER",
    ) -> None:
        if run.status in {"SUCCEEDED", "FAILED", "MANUAL", "CANCELLED"}:
            return
        wf = state.setdefault(self.state_key, {})
        wf["outcome"] = outcome
        wf["stage"] = "MANUAL"
        wf["result_content"] = message
        state["result_summary"] = {
            "workflow": self.workflow_name,
            "outcome": outcome,
            "content": message,
            "execution_mode": run.execution_mode,
            "routing_reason": state.get("execution_routing_reason") or state.get("routing_reason"),
            "confidence": state.get("routing_confidence", state.get("confidence")),
            "domains": state.get("routing_domains", state.get("domains")),
            "injected_skills": state.get("injected_skills") or [],
            "allowed_tools": state.get("allowed_tools") or [],
            "entities": state.get("entities") or {},
            "transfer_reason": transfer_reason,
            "citations": state.get("citations") or [],
            "model_analysis": state.get("model_analysis"),
            "tool_results": list(wf.get("tool_results") or []),
            "tool_trace": list(state.get("tool_trace") or []),
            "steps": state.get("step_count"),
            "tool_calls": state.get("tool_call_count"),
        }
        self._record_verification(
            state,
            f"{self.workflow_name}_manual_handoff",
            True,
            {"outcome": outcome, "transfer_reason": transfer_reason},
        )
        self._emit_model_analysis_event(session, run, state)
        state.update(self.worker._lease_state())
        transition_run(
            session,
            run,
            "MANUAL",
            payload={"trigger": f"{self.workflow_name}_manual", "outcome": outcome},
            node="manual",
            state=state,
            terminal_reason=terminal_reason,
            error_code=error_code,
            error_message=message,
            progress=max(run.progress, 100),
            clear_lease=True,
        )
        session.commit()


__all__ = [
    "BusinessWorkflow",
    "WorkflowAborted",
    "collect_uuid_values",
    "content_hash",
    "extract_datetime_tokens",
    "extract_float",
    "extract_int",
    "extract_iso_datetime",
    "extract_json_payload",
    "extract_labeled_text",
    "extract_labeled_uuid",
    "extract_list",
    "extract_time_range",
    "first_uuid_text",
    "is_uuid_text",
    "kv_text",
    "normalize_datetime_token",
    "pick",
    "recursive_get",
    "safe_call_id",
    "value_text",
]
