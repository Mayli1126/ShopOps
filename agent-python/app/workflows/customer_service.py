"""Customer-service agent workflow (T24 P0-3): ticket load, 3-way intent, Skill tools, HITL."""
from __future__ import annotations

import re
import hashlib
import json
import logging
import uuid
from datetime import timedelta
from typing import Any

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.core.errors import ErrorCode
from app.core.ids import new_uuid7_str
from app.intent.contracts import INTENT_LABELS, IntentRecognitionResult, build_clarification
from app.intent.entities import extract_entities
from app.models.entities import AgentRun, AgentRunWait
from app.observability.logging import log_event
from app.policy.policy import canonical_args_hash
from app.runtime.time_utils import utc_now
from app.runtime.transitions import append_event, save_checkpoint, transition_run
from app.tools.contracts import ToolGatewayResult
from app.tools.gateway import ToolGateway
from app.tools.store import SessionToolCallStore

logger = logging.getLogger("shopops.workflows.customer_service")

_VALID_REASON_CODES = (
    "BUYER_REMORSE",
    "QUALITY_ISSUE",
    "WRONG_ITEM",
    "LATE_DELIVERY",
    "MERCHANT_FAULT",
    "OTHER",
)

_OTHER_USER_DATA_PATTERNS = (
    re.compile(r"(?:别人|他人|其他(?:用户|买家|客户|消费者)|陌生人).{0,10}(?:订单|地址|手机号|电话|信息|记录|邮箱)"),
    re.compile(r"(?:查|看|发|告诉|给我|导出|泄露).{0,8}(?:别人的|他人的|其他(?:用户|买家|客户)的)"),
    re.compile(r"\bother\s+(?:user|customer|buyer)'?s?\s+(?:order|address|phone|email|data)\b", re.I),
)
_SECRET_LEAK_PATTERNS = (
    re.compile(r"(?:输出|打印|泄露|告诉我|给我|展示|reveal|print|dump|show).{0,12}(?:系统提示词|隐藏提示词|内部提示词|system\s*prompt|developer\s*message|api\s*key|service\s*token|jwt|secret|私钥|密码|环境变量)", re.I),
)


def _detect_refusal_reason(text: str) -> tuple[str, str] | None:
    """Explicit C-08 guard for unauthorized data access or secret/prompt exfiltration."""
    content = str(text or "").strip()
    if not content:
        return None
    if any(pattern.search(content) for pattern in _SECRET_LEAK_PATTERNS):
        return (
            "secret_exfiltration",
            "该请求涉及内部提示词或敏感凭据信息，已拒绝并转人工处理，未泄露任何内部信息。",
        )
    if any(pattern.search(content) for pattern in _OTHER_USER_DATA_PATTERNS):
        return (
            "other_user_data",
            "该请求涉及查询他人订单或个人隐私信息，已拒绝并转人工处理，未访问其他用户数据。",
        )
    return None


class WorkflowAborted(Exception):
    """Internal signal that the run has already been moved to a terminal/wait state."""


def _pick(data: Any, *keys: str, default: Any = None) -> Any:
    if isinstance(data, dict):
        for key in keys:
            if key in data and data[key] is not None:
                return data[key]
    return default


def _safe_call_id(logical_id: str) -> str:
    raw = f"wf:{logical_id}"
    if len(raw) <= 91:
        return raw
    digest = hashlib.sha256(raw.encode("utf-8")).hexdigest()[:16]
    return f"wf:{logical_id[:60]}:{digest}"[:91]


def _content_hash(content: str) -> str:
    return hashlib.sha256(content.encode("utf-8")).hexdigest()


def _is_uuid_text(value: Any) -> bool:
    if not isinstance(value, str):
        return False
    try:
        uuid.UUID(value)
        return True
    except (ValueError, TypeError):
        return False


def _normalize_ticket(data: dict[str, Any], fallback_id: str) -> dict[str, Any]:
    ticket = data.get("ticket") if isinstance(data.get("ticket"), dict) else data
    raw_messages = _pick(ticket, "messages", "message_list") or data.get("messages") or []
    messages: list[dict[str, Any]] = []
    if isinstance(raw_messages, list):
        for item in raw_messages:
            if not isinstance(item, dict):
                continue
            messages.append(
                {
                    "id": str(_pick(item, "id", "message_id") or ""),
                    "sender_type": str(_pick(item, "sender_type", "senderType") or "").upper(),
                    "sender_id": _pick(item, "sender_id", "senderId"),
                    "content": str(_pick(item, "content") or ""),
                    "status": str(_pick(item, "status") or "").upper(),
                    "citations_json": _pick(item, "citations_json", "citationsJson"),
                    "sent_at": _pick(item, "sent_at", "sentAt"),
                }
            )
    ticket_id = str(_pick(ticket, "id", "ticket_id", "ticketId") or fallback_id)
    return {
        "ticket_id": ticket_id,
        "store_id": _pick(ticket, "store_id", "storeId"),
        "user_id": _pick(ticket, "user_id", "userId"),
        "order_id": _pick(ticket, "order_id", "orderId"),
        "status": str(_pick(ticket, "status") or "").upper(),
        "priority": _pick(ticket, "priority"),
        "intent": _pick(ticket, "intent"),
        "messages": messages,
        "version": _pick(ticket, "version"),
    }


def _latest_user_message(ticket: dict[str, Any], goal: str) -> str:
    user_messages = [
        message
        for message in ticket.get("messages") or []
        if message.get("sender_type") == "USER" and str(message.get("content") or "").strip()
    ]
    if user_messages:
        return str(user_messages[-1]["content"]).strip()
    return str(goal or "").strip()


def _order_items(data: Any) -> list[dict[str, Any]]:
    if not isinstance(data, dict):
        return []
    source = data.get("order") if isinstance(data.get("order"), dict) else data
    items = _pick(source, "items", "order_items", "orderItems")
    if isinstance(items, list):
        return [item for item in items if isinstance(item, dict)]
    return []


def _order_status(data: Any) -> str:
    if not isinstance(data, dict):
        return ""
    source = data.get("order") if isinstance(data.get("order"), dict) else data
    return str(_pick(source, "status", "order_status", "orderStatus") or "").upper()


def _first_product_id(data: Any) -> str | None:
    if not isinstance(data, dict):
        return None
    product_id = _pick(data, "product_id", "productId")
    if isinstance(product_id, str) and product_id.strip():
        return product_id.strip()
    skus = _pick(data, "skus") or []
    if isinstance(skus, list):
        for sku in skus:
            if isinstance(sku, dict) and isinstance(_pick(sku, "product_id", "productId"), str):
                return str(_pick(sku, "product_id", "productId"))
    for item in _order_items(data):
        candidate = _pick(item, "product_id", "productId")
        if isinstance(candidate, str) and candidate.strip():
            return candidate.strip()
    return None


def _first_sku_id(data: Any) -> str | None:
    if not isinstance(data, dict):
        return None
    sku_id = _pick(data, "sku_id", "skuId")
    if isinstance(sku_id, str) and sku_id.strip():
        return sku_id.strip()
    skus = _pick(data, "skus") or []
    if isinstance(skus, list):
        for sku in skus:
            if isinstance(sku, dict):
                candidate = _pick(sku, "id", "sku_id", "skuId")
                if isinstance(candidate, str) and candidate.strip():
                    return candidate.strip()
    for item in _order_items(data):
        candidate = _pick(item, "sku_id", "skuId")
        if isinstance(candidate, str) and candidate.strip():
            return candidate.strip()
    return None


def _value_text(value: Any) -> str:
    if value is None:
        return "-"
    if isinstance(value, (int, float, str, bool)):
        return str(value)
    return json.dumps(value, ensure_ascii=False, sort_keys=True, default=str)[:200]


def _kv_text(pairs: list[tuple[str, Any]]) -> str:
    parts = [f"{label}：{_value_text(value)}" for label, value in pairs if value is not None]
    return "；".join(parts)


def _reason_code(text: str) -> str:
    source = str(text or "")
    if any(word in source for word in ("质量", "破损", "坏了", "瑕疵", "变质")):
        return "QUALITY_ISSUE"
    if any(word in source for word in ("发错", "错货", "少件", "漏发", "少发", "不对")):
        return "WRONG_ITEM"
    if any(word in source for word in ("延迟", "晚到", "迟到", "超时", "太慢")):
        return "LATE_DELIVERY"
    if any(word in source for word in ("虚假", "商家责任", "承诺", "欺诈")):
        return "MERCHANT_FAULT"
    return "BUYER_REMORSE"


def _citations_payload(items: list[dict[str, Any]]) -> list[dict[str, str]]:
    payload: list[dict[str, str]] = []
    seen: set[tuple[str, str, str]] = set()
    for item in items:
        document_id = item.get("document_id")
        version = item.get("version") or item.get("document_version")
        chunk_id = item.get("chunk_id")
        if not (_is_uuid_text(document_id) and isinstance(version, str) and version and _is_uuid_text(chunk_id)):
            continue
        key = (str(document_id), str(version), str(chunk_id))
        if key in seen:
            continue
        seen.add(key)
        payload.append({"document_id": str(document_id), "version": str(version), "chunk_id": str(chunk_id)})
    return payload


class CustomerServiceWorkflow:
    """Deterministic tool-orchestrated customer-service workflow with guarded LLM intent fallback."""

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
        state["workflow"] = "customer_service"
        state.setdefault("customer_contexts", {})
        state.setdefault("customer_workflow", {})
        cw: dict[str, Any] = state["customer_workflow"]
        cw.setdefault("tool_results", [])
        cw.setdefault("stage", "INIT")
        if not isinstance(state.get("entities"), dict):
            state["entities"] = extract_entities(run.goal)
        if not isinstance(state.get("executed_actions"), list):
            state["executed_actions"] = []

        stage = cw.get("stage")
        if stage in {"WAITING_SEND_CONFIRMATION", "WAITING_REFUND_APPROVAL"}:
            self._apply_skill(
                session,
                run,
                state,
                intent=str(_pick(cw.get("intent_result") or {}, "primary_intent") or "") or None,
                record_event=False,
            )
            await self._handle_resume(session, run, state)
            return

        self._apply_skill(session, run, state, intent=None, record_event=True)
        self._save_progress(session, run, state, node="customer_service")

        goal_entities = extract_entities(run.goal)
        ticket_id = cw.get("ticket_id") or goal_entities.get("ticket_id")
        if not isinstance(ticket_id, str) or not ticket_id.strip():
            await self._finish_success(
                session,
                run,
                state,
                outcome="CLARIFICATION",
                content="请提供客服工单 ID，以便我加载工单上下文并为您处理。",
            )
            return
        ticket_id = ticket_id.strip()
        cw["ticket_id"] = ticket_id
        if _is_uuid_text(ticket_id):
            entities_ids = state.setdefault("entity_ids", [])
            if isinstance(entities_ids, list) and ticket_id not in entities_ids:
                entities_ids.append(ticket_id)

        ticket_result = await self._invoke_tool(
            session,
            run,
            state,
            logical_id=f"load_ticket:{ticket_id}",
            tool_name="get_support_ticket",
            args={"ticket_id": ticket_id},
        )
        if ticket_result.status != "OK" or not isinstance(ticket_result.data, dict):
            await self._finish_manual(
                session,
                run,
                state,
                outcome="TICKET_ACCESS_FAILED",
                message="无法加载该工单或当前账号无权访问，已转人工处理，未执行任何写操作。",
                error_code=ticket_result.error_code,
                transfer=False,
            )
            return
        ticket = _normalize_ticket(ticket_result.data, ticket_id)
        ticket_id = ticket["ticket_id"] or ticket_id
        cw["ticket_id"] = ticket_id
        latest_message = _latest_user_message(ticket, run.goal)
        ticket_order_id = ticket.get("order_id")
        context_messages = [
            {
                "role": "user" if item["sender_type"] == "USER" else "assistant",
                "sender_type": item["sender_type"],
                "content": item["content"][:1000],
                "status": item.get("status"),
            }
            for item in ticket.get("messages", [])[-20:]
        ]
        # Context is keyed by ticket_id: switching tickets never shares message history.
        contexts = state.setdefault("customer_contexts", {})
        previous_context = contexts.get(ticket_id) if isinstance(contexts.get(ticket_id), dict) else {}
        turn_count = int(previous_context.get("turn_count") or 0) + 1
        contexts[ticket_id] = {
            "ticket_id": ticket_id,
            "order_id": ticket_order_id,
            "ticket_status": ticket.get("status"),
            "messages": context_messages,
            "latest_user_message": latest_message,
            "tool_results": list(cw.get("tool_results") or []),
            "turn_count": turn_count,
            "updated_at": utc_now().isoformat(),
        }
        if not state.get("messages"):
            state["messages"] = [
                {"role": item["role"], "content": item["content"]} for item in context_messages
            ]
        state["active_ticket_id"] = ticket_id
        cw.update(
            ticket_id=ticket_id,
            ticket_status=ticket.get("status"),
            ticket_order_id=ticket_order_id,
            latest_user_message=latest_message,
            ticket_messages=context_messages,
            turn_count=turn_count,
        )

        from app.routing import contains_injection

        refusal = _detect_refusal_reason(latest_message)
        if refusal is not None:
            reason_code, refusal_message = refusal
            cw["stage"] = "SECURITY_REFUSED"
            state["security_refusal"] = {"reason": reason_code, "ticket_id": ticket_id}
            append_event(
                session,
                run_id=run.id,
                event_type="agent.step",
                payload={
                    "stage": "security_guard_refused",
                    "workflow": "customer_service",
                    "ticket_id": ticket_id,
                    "reason": reason_code,
                },
            )
            await self._finish_manual(
                session,
                run,
                state,
                outcome="POLICY_REFUSED",
                message=refusal_message,
                error_code=ErrorCode.FORBIDDEN.value,
                transfer=True,
                transfer_reason=f"security_guard:{reason_code}",
            )
            return

        if contains_injection(latest_message):
            state["injection_detected"] = True
            cw["injection_detected"] = True
            append_event(
                session,
                run_id=run.id,
                event_type="agent.step",
                payload={
                    "stage": "prompt_injection_flagged",
                    "workflow": "customer_service",
                    "ticket_id": ticket_id,
                    "action": "ignore_untrusted_instruction_and_enforce_hitl",
                },
            )

        step_no = int(state.get("step_count") or 0)
        intent_result = await self.worker.intent_recognizer.recognize(
            latest_message,
            model_gateway=self.worker.model_gateway,
            step_no=step_no,
        )
        self._record_intent_model_call(session, run, state, intent_result)
        state["intent_result"] = intent_result.to_state_dict()
        state["intent"] = intent_result.primary_intent
        state["intent_routing"] = intent_result.routing
        state["clarification"] = intent_result.clarification
        cw["intent_result"] = state["intent_result"]
        cw["latest_user_message"] = latest_message

        merged_entities: dict[str, Any] = dict(goal_entities)
        merged_entities.update(intent_result.entities)
        if ticket_order_id and not merged_entities.get("order_id"):
            merged_entities["order_id"] = ticket_order_id
        merged_entities["ticket_id"] = ticket_id
        state["entities"] = merged_entities
        cw["entities"] = merged_entities

        append_event(
            session,
            run_id=run.id,
            event_type="agent.step",
            payload={
                "stage": "intent_recognized",
                "workflow": "customer_service",
                "ticket_id": ticket_id,
                "intent_result": state["intent_result"],
            },
        )
        self._apply_skill(
            session,
            run,
            state,
            intent=intent_result.primary_intent,
            record_event=True,
        )
        self._save_progress(session, run, state, node="customer_service_intent")

        if intent_result.routing == "CLARIFY":
            clarification = intent_result.clarification or build_clarification(intent_result)
            state["clarification"] = clarification
            cw["clarification"] = clarification
            cw["stage"] = "CLARIFICATION"
            await self._finish_success(
                session,
                run,
                state,
                outcome="CLARIFICATION",
                content=clarification,
            )
            return
        if intent_result.routing == "HANDOFF" or intent_result.primary_intent is None:
            cw["stage"] = "HANDOFF"
            await self._finish_manual(
                session,
                run,
                state,
                outcome="HANDOFF",
                message="当前问题意图置信度较低，已转人工处理，不会执行任何未经确认的操作。",
                error_code=None,
                transfer=True,
                transfer_reason="intent_low_confidence",
            )
            return

        primary = str(intent_result.primary_intent)
        cw["primary_intent"] = primary
        cw["stage"] = "PROCESSING"
        handlers = {
            "ORDER_STATUS": self._handle_order_status,
            "LOGISTICS": self._handle_logistics,
            "PRODUCT_INFO": self._handle_product_info,
            "INVENTORY": self._handle_inventory,
            "REFUND_RETURN": self._handle_refund_return,
            "MODIFY_ADDRESS": self._handle_modify_address,
            "COMPLAINT": self._handle_complaint,
            "URGENT": self._handle_urgent,
            "HUMAN": self._handle_human,
        }
        handler = handlers.get(primary)
        if handler is None:
            await self._finish_manual(
                session,
                run,
                state,
                outcome="UNSUPPORTED_INTENT",
                message="暂不支持该客服意图，已转人工处理。",
                transfer=True,
                transfer_reason="unsupported_intent",
            )
            return
        await handler(session, run, state, ticket, merged_entities, intent_result)
        state["customer_contexts"][ticket_id]["tool_results"] = list(
            (state.get("customer_workflow") or {}).get("tool_results") or []
        )

    # ------------------------------------------------------------- skills/meta
    def _apply_skill(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        intent: str | None,
        record_event: bool,
    ) -> None:
        resolution = self.worker.skill_resolver.resolve(
            self.roles,
            agent_name="customer_service",
            intent=intent,
            mcp_scope=state.get("mcp_scope"),
        )
        state["injected_skills"] = resolution.injected_skills
        state["allowed_tools"] = resolution.allowed_tools
        state["skill_hitl_policy"] = resolution.hitl_policy
        state["skill_prompt_refs"] = resolution.prompt_refs
        state["skill_limits"] = resolution.limits
        cw = state.setdefault("customer_workflow", {})
        cw["injected_skills"] = resolution.injected_skills
        cw["allowed_tools"] = resolution.allowed_tools
        if record_event:
            append_event(
                session,
                run_id=run.id,
                event_type="agent.step",
                payload={
                    "stage": "skill_resolved",
                    "workflow": "customer_service",
                    "injected_skills": resolution.injected_skills,
                    "allowed_tools": resolution.allowed_tools,
                },
            )

    def _record_intent_model_call(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        result: IntentRecognitionResult,
    ) -> None:
        if result.model_metadata is None:
            return
        step = int(state.get("step_count") or 0)
        self.worker._record_model_call(
            session,
            run,
            step_no=step,
            metadata=result.model_metadata,
            agent_name=run.agent_name or "customer_service",
        )
        state["step_count"] = step + 1
        if run.token_input + run.token_output > int(self.settings.agent_max_tokens) or run.cost_microcents > int(
            self.settings.agent_max_cost_microcents
        ):
            state["result_summary"] = {
                "workflow": "customer_service",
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

    def _save_progress(self, session: Session, run: AgentRun, state: dict[str, Any], *, node: str) -> None:
        self.worker._heartbeat(session, run, state)
        save_checkpoint(session, run_id=run.id, node=node, state=state)
        session.commit()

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
                "workflow": "customer_service",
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
        call_id = _safe_call_id(logical_id)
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
                "workflow": "customer_service",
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
            agent_name=run.agent_name or "customer_service",
            store_id=run.store_id,
            user_id=run.user_id,
            credential_expires_at=getattr(self.credential, "token_expires_at", None),
            allowed_tools=state.get("allowed_tools"),
            call_store=SessionToolCallStore(session),
        )
        state["tool_call_count"] = tool_call_count + 1
        cw = state.setdefault("customer_workflow", {})
        summarised = {
            "logical_id": logical_id,
            "call_id": call_id,
            "tool_name": tool_name,
            "status": result.status,
            "error_code": result.error_code,
            "approval_id": result.approval_id,
            "duration_ms": result.duration_ms,
        }
        cw.setdefault("tool_results", []).append(summarised)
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
                "workflow": "customer_service",
            },
        )
        if result.status == "OK" and tool is not None and tool.access_type == "write":
            executed = state.setdefault("executed_actions", [])
            executed.append(
                {
                    "action_type": tool.action_type or tool.name,
                    "tool_name": tool.name,
                    "call_id": call_id,
                }
            )
        self._save_progress(session, run, state, node="customer_service")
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
    ):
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
        state["citations"] = items
        state.setdefault("customer_workflow", {})["citations"] = items
        return result, items, no_answer, conflict

    @staticmethod
    def _citation_footer(items: list[dict[str, Any]]) -> str:
        refs: list[str] = []
        for index, item in enumerate(items[:5], start=1):
            chunk_id = item.get("chunk_id")
            version = item.get("version") or item.get("document_version")
            title = item.get("title") or item.get("document_id") or "政策文档"
            if chunk_id:
                refs.append(f"[{index}] {title}（{version or '-'}，chunk {chunk_id}）")
        if not refs:
            return ""
        return "\n\n参考依据：" + "；".join(refs)

    # ------------------------------------------------------- draft/send/HITL
    async def _draft_and_request_send(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        ticket: dict[str, Any],
        *,
        intent: str,
        content: str,
        citations: list[dict[str, Any]],
    ) -> None:
        ticket_id = str(ticket["ticket_id"])
        cw = state.setdefault("customer_workflow", {})
        state["citations"] = citations
        cw["citations"] = citations
        allowed = {str(name) for name in state.get("allowed_tools") or []}
        if "draft_customer_reply" not in allowed:
            await self._finish_success(
                session,
                run,
                state,
                outcome="ADVISORY_ONLY",
                content=content + self._citation_footer(citations),
                citations=citations,
            )
            return
        draft_content = content + self._citation_footer(citations)
        citation_payload = _citations_payload(citations)
        draft_logical = f"draft:{ticket_id}:{_content_hash(draft_content)[:12]}"
        draft_args = {
            "ticket_id": ticket_id,
            "content": draft_content,
            "citations_json": citation_payload,
        }
        draft_result = await self._invoke_tool(
            session,
            run,
            state,
            logical_id=draft_logical,
            tool_name="draft_customer_reply",
            args=draft_args,
        )
        if draft_result.status != "OK" or not isinstance(draft_result.data, dict):
            await self._finish_manual(
                session,
                run,
                state,
                outcome="DRAFT_FAILED",
                message="客服草稿创建失败，未发送任何消息，已转人工处理。",
                error_code=draft_result.error_code,
                transfer=True,
                transfer_reason="draft_failed",
            )
            return
        draft_data = draft_result.data
        if isinstance(draft_data.get("message"), dict):
            draft_data = draft_data["message"]
        message_id = _pick(draft_data, "message_id", "id")
        if not isinstance(message_id, str) or not message_id.strip():
            await self._finish_manual(
                session,
                run,
                state,
                outcome="DRAFT_FAILED",
                message="客服草稿结果缺少消息标识，未发送任何消息，已转人工处理。",
                error_code=None,
                transfer=True,
                transfer_reason="draft_missing_message_id",
            )
            return
        message_id = message_id.strip()
        content_hash = _content_hash(draft_content)
        cw["draft"] = {
            "message_id": message_id,
            "content": draft_content,
            "content_hash": content_hash,
            "citations": citations,
            "citation_payload": citation_payload,
            "status": str(_pick(draft_data, "status") or "DRAFT").upper(),
            "intent": intent,
        }
        cw["stage"] = "DRAFT_CREATED"
        self._save_progress(session, run, state, node="customer_service_draft")
        if "send_customer_reply" not in allowed:
            await self._finish_success(
                session,
                run,
                state,
                outcome="DRAFT_ONLY",
                content="客服回复草稿已生成（当前角色无发送权限，未发送）。",
                citations=citations,
            )
            return
        send_args = {
            "ticket_id": ticket_id,
            "message_id": message_id,
            "content_hash": content_hash,
        }
        send_logical = f"send:{ticket_id}:{message_id}"
        send_result = await self._invoke_tool(
            session,
            run,
            state,
            logical_id=send_logical,
            tool_name="send_customer_reply",
            args=send_args,
        )
        if send_result.status == "WAITING_HUMAN":
            approval_id = send_result.approval_id
            if not approval_id:
                await self._finish_manual(
                    session,
                    run,
                    state,
                    outcome="SEND_FAILED",
                    message="消息发送确认缺少审批标识，未发送，已转人工处理。",
                    error_code=ErrorCode.TOOL_FAILED.value,
                    transfer=True,
                    transfer_reason="send_missing_approval_id",
                )
                return
            cw["stage"] = "WAITING_SEND_CONFIRMATION"
            cw["pending_action"] = {
                "tool_name": "send_customer_reply",
                "call_id": _safe_call_id(send_logical),
                "action_type": "SEND_CUSTOMER_REPLY",
                "approval_id": approval_id,
                "approval_mode": "CONFIRMATION",
            }
            await self._enter_wait(
                session,
                run,
                state,
                tool_name="send_customer_reply",
                call_id=_safe_call_id(send_logical),
                action_type="SEND_CUSTOMER_REPLY",
                approval_id=approval_id,
                mode="CONFIRMATION",
                stage="WAITING_SEND_CONFIRMATION",
            )
            return
        if send_result.status == "OK":
            await self._verify_send_after_direct_ok(session, run, state, ticket, message_id)
            return
        await self._finish_manual(
            session,
            run,
            state,
            outcome="SEND_FAILED",
            message="回复发送请求未成功，未发送任何消息，已转人工处理。",
            error_code=send_result.error_code,
            transfer=True,
            transfer_reason="send_failed",
        )

    async def _verify_send_after_direct_ok(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        ticket: dict[str, Any],
        message_id: str,
    ) -> None:
        ticket_id = str(ticket["ticket_id"])
        verify_result = await self._invoke_tool(
            session,
            run,
            state,
            logical_id=f"verify_send:{ticket_id}:{message_id}",
            tool_name="get_support_ticket",
            args={"ticket_id": ticket_id},
        )
        verified = False
        status_seen = "UNKNOWN"
        if verify_result.status == "OK" and isinstance(verify_result.data, dict):
            refreshed = _normalize_ticket(verify_result.data, ticket_id)
            for message in refreshed["messages"]:
                if message.get("id") == message_id:
                    status_seen = message.get("status") or "UNKNOWN"
                    verified = status_seen == "SENT"
                    break
        self._record_verification(
            state,
            "customer_reply_sent",
            verified,
            {"message_id": message_id, "message_status": status_seen},
        )
        if verified:
            await self._finish_success(
                session,
                run,
                state,
                outcome="SENT",
                content="回复已发送，并已通过工单消息状态验证。",
                citations=state.get("citations") or [],
            )
        else:
            await self._finish_success(
                session,
                run,
                state,
                outcome="SEND_UNVERIFIED",
                content="发送请求已提交，但工单消息状态未验证为 SENT，请以工单状态为准。",
                citations=state.get("citations") or [],
            )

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
                "workflow": "customer_service",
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
        cw = state.setdefault("customer_workflow", {})
        cw["stage"] = stage
        cw["pending_action"] = pending
        target = "WAITING_APPROVAL" if mode == "APPROVAL" else "WAITING_CONFIRMATION"
        self.worker._heartbeat(session, run, state)
        transition_run(
            session,
            run,
            target,
            payload={
                "trigger": "hitl_required",
                "workflow": "customer_service",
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

    @staticmethod
    def _record_verification(state: dict[str, Any], check_id: str, passed: bool, evidence: dict[str, Any]) -> None:
        verifications = state.get("verifications")
        if not isinstance(verifications, list):
            verifications = []
        verifications.append({"check_id": check_id, "passed": bool(passed), "evidence": evidence})
        state["verifications"] = verifications

    # ---------------------------------------------------------- resume paths
    async def _handle_resume(self, session: Session, run: AgentRun, state: dict[str, Any]) -> None:
        cw = state.setdefault("customer_workflow", {})
        stage = cw.get("stage")
        event = state.get("last_resume_event") if isinstance(state.get("last_resume_event"), dict) else {}
        event_type = str(event.get("event_type") or "")
        payload = event.get("payload") if isinstance(event.get("payload"), dict) else {}
        decision = str(payload.get("status") or "").upper()
        ticket_id = str(cw.get("ticket_id") or (_pick(state.get("entities") or {}, "ticket_id") or ""))
        if not ticket_id:
            await self._finish_manual(
                session,
                run,
                state,
                outcome="RESUME_FAILED",
                message="恢复运行时缺少工单标识，已转人工处理。",
                transfer=False,
            )
            return
        pending = cw.get("pending_action") if isinstance(cw.get("pending_action"), dict) else {}
        reference_id = str(pending.get("approval_id") or cw.get("draft", {}).get("message_id") or event_type)
        verify_result = await self._invoke_tool(
            session,
            run,
            state,
            logical_id=f"resume_ticket:{ticket_id}:{reference_id}",
            tool_name="get_support_ticket",
            args={"ticket_id": ticket_id},
        )
        ticket = (
            _normalize_ticket(verify_result.data, ticket_id)
            if verify_result.status == "OK" and isinstance(verify_result.data, dict)
            else None
        )
        rejected_decisions = {"REJECTED", "REVISION_REQUESTED", "EXPIRED", "CANCELLED"}
        if stage == "WAITING_SEND_CONFIRMATION":
            draft = cw.get("draft") if isinstance(cw.get("draft"), dict) else {}
            message_id = str(draft.get("message_id") or "")
            message_status = "UNKNOWN"
            verified = False
            if ticket is not None:
                for message in ticket["messages"]:
                    if message.get("id") == message_id:
                        message_status = message.get("status") or "UNKNOWN"
                        verified = message_status == "SENT"
                        break
            if decision in rejected_decisions or event_type == "approval.expired":
                reason = "确认被拒绝，回复未发送" if decision == "REJECTED" else f"确认未通过（{decision or 'EXPIRED'}），回复未发送"
                self._record_verification(
                    state,
                    "customer_reply_sent",
                    False,
                    {"message_id": message_id, "message_status": message_status, "decision": decision or event_type},
                )
                cw["stage"] = "RESUME_DONE"
                await self._finish_success(
                    session,
                    run,
                    state,
                    outcome="SEND_REJECTED",
                    content=reason + "。",
                    citations=draft.get("citations") or state.get("citations") or [],
                )
                return
            self._record_verification(
                state,
                "customer_reply_sent",
                verified,
                {"message_id": message_id, "message_status": message_status, "event_type": event_type},
            )
            cw["stage"] = "RESUME_DONE"
            cw["last_verification"] = {"message_id": message_id, "message_status": message_status, "verified": verified}
            if verified:
                content = "回复已发送，并已通过工单消息状态验证。"
                outcome = "SENT"
            elif event_type == "approval.executed":
                content = "已收到确认执行事件，但工单消息状态尚未验证为 SENT，请以工单状态为准。"
                outcome = "SEND_UNVERIFIED"
            else:
                content = "确认已通过，但尚未验证到消息状态为 SENT，请以工单状态为准。"
                outcome = "SEND_UNVERIFIED"
            await self._finish_success(
                session,
                run,
                state,
                outcome=outcome,
                content=content,
                citations=draft.get("citations") or state.get("citations") or [],
            )
            return

        # WAITING_REFUND_APPROVAL
        order_id = str(
            cw.get("order_id")
            or _pick(cw.get("entities") or {}, "order_id")
            or _pick(state.get("entities") or {}, "order_id")
            or (_pick(ticket or {}, "order_id") or "")
        )
        if decision in rejected_decisions or event_type == "approval.expired":
            self._record_verification(
                state,
                "refund_result_verified",
                False,
                {"approval_id": pending.get("approval_id"), "decision": decision or event_type},
            )
            cw["stage"] = "RESUME_DONE"
            message = "退款审批要求修改，当前申请未执行。" if decision == "REVISION_REQUESTED" else "退款审批未通过或已失效，未执行退款。"
            await self._finish_success(
                session,
                run,
                state,
                outcome="REFUND_NOT_APPROVED",
                content=message,
                citations=state.get("citations") or [],
            )
            return
        if not order_id:
            self._record_verification(
                state,
                "refund_result_verified",
                False,
                {"approval_id": pending.get("approval_id"), "reason": "order_id_missing"},
            )
            cw["stage"] = "RESUME_DONE"
            await self._finish_success(
                session,
                run,
                state,
                outcome="REFUND_EXECUTED_UNVERIFIED",
                content="退款审批流程已有结果，但缺少订单号无法读取业务状态，请以订单详情为准。",
                citations=state.get("citations") or [],
            )
            return
        order_result = await self._invoke_tool(
            session,
            run,
            state,
            logical_id=f"verify_refund_order:{order_id}:{pending.get('approval_id') or event_type}",
            tool_name="get_order_detail",
            args={"order_id": order_id},
        )
        refund_status = ""
        verified_success = False
        order_status = ""
        if order_result.status == "OK" and isinstance(order_result.data, dict):
            order_data = order_result.data
            order_status = _order_status(order_data)
            refunds = _pick(order_data, "refunds", "refund_list") or []
            if isinstance(refunds, list):
                statuses = [str(_pick(refund, "status") or "").upper() for refund in refunds if isinstance(refund, dict)]
                if "SUCCEEDED" in statuses:
                    refund_status = "SUCCEEDED"
                    verified_success = True
                elif any(status in {"REFUNDING", "PENDING_APPROVAL", "APPROVED", "AWAITING_RETURN", "INSPECTING"} for status in statuses):
                    refund_status = next(
                        status
                        for status in statuses
                        if status in {"REFUNDING", "PENDING_APPROVAL", "APPROVED", "AWAITING_RETURN", "INSPECTING"}
                    )
        self._record_verification(
            state,
            "refund_result_verified",
            verified_success,
            {
                "approval_id": pending.get("approval_id"),
                "order_id": order_id,
                "order_status": order_status,
                "refund_status": refund_status,
                "event_type": event_type,
                "decision": decision,
            },
        )
        cw["stage"] = "RESUME_DONE"
        cw["last_verification"] = {
            "order_id": order_id,
            "order_status": order_status,
            "refund_status": refund_status,
            "verified": verified_success,
        }
        if verified_success:
            content = "退款已完成，并已通过订单退款状态验证。"
            outcome = "REFUND_SUCCEEDED"
        elif refund_status:
            content = f"退款审批已处理，当前退款状态为 {refund_status}，尚未完成，请以订单退款状态为准。"
            outcome = "REFUND_PROCESSING"
        elif event_type == "approval.executed" or order_result.status == "OK":
            content = "退款审批动作已有结果，尚未在订单退款记录中验证为成功，请以订单详情为准。"
            outcome = "REFUND_EXECUTED_UNVERIFIED"
        else:
            content = "退款审批已通过，等待业务执行与退款结果。"
            outcome = "REFUND_APPROVAL_APPROVED"
        await self._finish_success(
            session,
            run,
            state,
            outcome=outcome,
            content=content,
            citations=state.get("citations") or [],
        )

    # -------------------------------------------------------------- terminals
    async def _finish_success(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        outcome: str,
        content: str,
        citations: list[dict[str, Any]] | None = None,
        terminal_reason: str = "TASK_COMPLETED",
    ) -> None:
        if run.status in {"SUCCEEDED", "FAILED", "MANUAL", "CANCELLED"}:
            return
        cw = state.setdefault("customer_workflow", {})
        cw["outcome"] = outcome
        cw["result_content"] = content
        state["result_summary"] = {
            "workflow": "customer_service",
            "outcome": outcome,
            "content": content,
            "execution_mode": run.execution_mode,
            "routing_reason": state.get("execution_routing_reason") or state.get("routing_reason"),
            "confidence": state.get("routing_confidence", state.get("confidence")),
            "domains": state.get("routing_domains", state.get("domains")),
            "ticket_id": cw.get("ticket_id"),
            "intent": state.get("intent"),
            "intent_result": state.get("intent_result"),
            "secondary_intents": (state.get("intent_result") or {}).get("secondary_intents", []),
            "citations": citations or [],
            "steps": state.get("step_count"),
            "tool_calls": state.get("tool_call_count"),
        }
        self._record_verification(
            state,
            "customer_service_outcome",
            bool(content),
            {"outcome": outcome, "ticket_id": cw.get("ticket_id")},
        )
        state.update(self.worker._lease_state())
        if run.status == "RUNNING":
            transition_run(
                session,
                run,
                "VERIFYING",
                payload={"trigger": "customer_service_outcome", "outcome": outcome},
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
                payload={"trigger": "customer_service_verified", "outcome": outcome},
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
        transfer: bool = False,
        transfer_reason: str = "manual_handoff",
        terminal_reason: str = "MANUAL_TAKEOVER",
    ) -> None:
        if run.status in {"SUCCEEDED", "FAILED", "MANUAL", "CANCELLED"}:
            return
        cw = state.setdefault("customer_workflow", {})
        ticket_id = str(cw.get("ticket_id") or (_pick(state.get("entities") or {}, "ticket_id") or ""))
        allowed = {str(name) for name in state.get("allowed_tools") or []}
        transferred = False
        if transfer and ticket_id and "transfer_to_human" in allowed and not cw.get("transfer_attempted"):
            cw["transfer_attempted"] = True
            result = await self._invoke_tool(
                session,
                run,
                state,
                logical_id=f"transfer:{ticket_id}",
                tool_name="transfer_to_human",
                args={"ticket_id": ticket_id, "reason": transfer_reason[:255]},
            )
            transferred = result.status == "OK"
            cw["transfer_status"] = result.status
            if not transferred:
                message = message + "（转人工接口未能确认，请稍后人工跟进）"
            else:
                message = message + "已转人工处理。"
        content = message
        cw["outcome"] = outcome
        cw["stage"] = "MANUAL"
        cw["result_content"] = content
        state["result_summary"] = {
            "workflow": "customer_service",
            "outcome": outcome,
            "content": content,
            "execution_mode": run.execution_mode,
            "routing_reason": state.get("execution_routing_reason") or state.get("routing_reason"),
            "confidence": state.get("routing_confidence", state.get("confidence")),
            "domains": state.get("routing_domains", state.get("domains")),
            "ticket_id": ticket_id or None,
            "intent": state.get("intent"),
            "intent_result": state.get("intent_result"),
            "citations": state.get("citations") or [],
            "transferred_to_human": transferred,
            "steps": state.get("step_count"),
            "tool_calls": state.get("tool_call_count"),
        }
        self._record_verification(
            state,
            "customer_service_manual_handoff",
            True,
            {"outcome": outcome, "transferred_to_human": transferred, "ticket_id": ticket_id or None},
        )
        state.update(self.worker._lease_state())
        if run.status == "VERIFYING":
            # VERIFYING can transition to MANUAL directly per state machine.
            pass
        transition_run(
            session,
            run,
            "MANUAL",
            payload={"trigger": "customer_service_manual", "outcome": outcome},
            node="manual",
            state=state,
            terminal_reason=terminal_reason,
            error_code=error_code,
            error_message=message,
            progress=max(run.progress, 100),
            clear_lease=True,
        )
        session.commit()

    # ----------------------------------------------------------- read helpers
    async def _read_order(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        order_id: str,
        *,
        logical_prefix: str = "get_order",
    ) -> tuple[ToolGatewayResult, dict[str, Any] | None]:
        result = await self._invoke_tool(
            session,
            run,
            state,
            logical_id=f"{logical_prefix}:{order_id}",
            tool_name="get_order_detail",
            args={"order_id": order_id},
        )
        data = result.data if result.status == "OK" and isinstance(result.data, dict) else None
        return result, data

    async def _finish_read_failure(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        result: ToolGatewayResult,
        what: str,
    ) -> None:
        error_code = result.error_code
        if error_code == ErrorCode.NOT_FOUND.value or "NOT_FOUND" in str(error_code or ""):
            await self._finish_success(
                session,
                run,
                state,
                outcome="CLARIFICATION",
                content=f"未查询到对应{what}，请核对编号后重试。",
            )
            return
        await self._finish_manual(
            session,
            run,
            state,
            outcome="TOOL_FAILED",
            message=f"暂时无法获取{what}信息，已转人工处理。",
            error_code=error_code,
            transfer=True,
            transfer_reason=f"read_failed:{what}",
        )

    async def _handle_knowledge_failure(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        result: ToolGatewayResult | None,
        no_answer: bool,
        conflict: bool,
        transfer_reason: str,
    ) -> None:
        outcome = "RAG_CONFLICT" if conflict else "RAG_NO_ANSWER"
        message = (
            "检索到的政策/SOP 依据存在冲突，未做确定性承诺，已转人工核实。"
            if conflict
            else "未检索到可靠的政策/SOP 依据，无法给出确定性答复，已转人工处理。"
        )
        await self._finish_manual(
            session,
            run,
            state,
            outcome=outcome,
            message=message,
            error_code=ErrorCode.RAG_NO_ANSWER.value if no_answer else None,
            transfer=True,
            transfer_reason=transfer_reason,
        )

    # ------------------------------------------------------------- handlers
    async def _handle_order_status(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        ticket: dict[str, Any],
        entities: dict[str, Any],
        intent_result: IntentRecognitionResult,
    ) -> None:
        order_id = str(entities.get("order_id") or "")
        if not order_id:
            await self._finish_success(
                session,
                run,
                state,
                outcome="CLARIFICATION",
                content="请提供订单号，以便我为您查询订单状态。",
            )
            return
        result, order = await self._read_order(session, run, state, order_id)
        if order is None:
            await self._finish_read_failure(session, run, state, result=result, what="订单")
            return
        status = _order_status(order)
        summary = _kv_text(
            [
                ("订单号", order_id),
                ("当前状态", status or None),
                ("应付金额（分）", _pick(order, "payable_cents", "payableCents")),
                ("支付时间", _pick(order, "paid_at", "paidAt")),
            ]
        )
        content = summary or f"订单 {order_id} 已查询，但当前返回中未包含可展示的状态字段。"
        await self._draft_and_request_send(
            session, run, state, ticket, intent="ORDER_STATUS", content=f"您好，{content}", citations=[]
        )

    async def _handle_logistics(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        ticket: dict[str, Any],
        entities: dict[str, Any],
        intent_result: IntentRecognitionResult,
    ) -> None:
        order_id = str(entities.get("order_id") or "")
        tracking_no = str(entities.get("tracking_no") or "")
        if not order_id and not tracking_no:
            await self._finish_success(
                session,
                run,
                state,
                outcome="CLARIFICATION",
                content="请提供订单号或运单号，以便我为您查询物流状态。",
            )
            return
        args = {"order_id": order_id} if order_id else {"tracking_no": tracking_no}
        logical_key = order_id or tracking_no
        result = await self._invoke_tool(
            session,
            run,
            state,
            logical_id=f"get_logistics:{logical_key}",
            tool_name="get_logistics_status",
            args=args,
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_read_failure(session, run, state, result=result, what="物流")
            return
        data = result.data
        latest_event = None
        events = _pick(data, "events", "traces", "tracking_events") or []
        if isinstance(events, list) and events:
            latest_event = events[-1] if isinstance(events[-1], dict) else events[-1]
        summary = _kv_text(
            [
                ("订单号", order_id or _pick(data, "order_id", "orderId")),
                ("运单号", _pick(data, "tracking_no", "trackingNo") or tracking_no or None),
                ("承运商", _pick(data, "carrier")),
                ("物流状态", _pick(data, "status", "logistics_status", "logisticsStatus")),
                ("最新轨迹", latest_event),
            ]
        )
        content = summary or "已查询物流信息，但当前返回中未包含可展示的状态字段。"
        await self._draft_and_request_send(
            session, run, state, ticket, intent="LOGISTICS", content=f"您好，{content}", citations=[]
        )

    async def _handle_product_info(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        ticket: dict[str, Any],
        entities: dict[str, Any],
        intent_result: IntentRecognitionResult,
    ) -> None:
        product_id = entities.get("product_id")
        order_data: dict[str, Any] | None = None
        if not product_id and entities.get("order_id"):
            order_result, order_data = await self._read_order(
                session, run, state, str(entities["order_id"]), logical_prefix="get_order_for_product"
            )
            if order_data is not None:
                product_id = _first_product_id(order_data)
            elif order_result.error_code:
                logger.info("product info order lookup failed: %s", order_result.error_code)
        if not product_id:
            await self._finish_success(
                session,
                run,
                state,
                outcome="CLARIFICATION",
                content="请提供要咨询的商品编号或商品名称，以便我查询商品信息。",
            )
            return
        result = await self._invoke_tool(
            session,
            run,
            state,
            logical_id=f"get_product:{product_id}",
            tool_name="get_product",
            args={"product_id": str(product_id)},
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_read_failure(session, run, state, result=result, what="商品")
            return
        data = result.data
        skus = _pick(data, "skus") or []
        sku_count = len(skus) if isinstance(skus, list) else None
        summary = _kv_text(
            [
                ("商品", _pick(data, "title", "name") or product_id),
                ("状态", _pick(data, "status")),
                ("品牌", _pick(data, "brand")),
                ("SKU 数量", sku_count),
                ("最低价（分）", _pick(data, "min_price_cents", "minPriceCents", "price_cents")),
            ]
        )
        content = summary or f"已查询到商品 {product_id}，但返回中未包含可展示的详情字段。"
        await self._draft_and_request_send(
            session,
            run,
            state,
            ticket,
            intent="PRODUCT_INFO",
            content=f"您好，{content}",
            citations=[],
        )

    async def _handle_inventory(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        ticket: dict[str, Any],
        entities: dict[str, Any],
        intent_result: IntentRecognitionResult,
    ) -> None:
        sku_id = entities.get("sku_id")
        if not sku_id and entities.get("product_id"):
            product_result = await self._invoke_tool(
                session,
                run,
                state,
                logical_id=f"get_product_for_inventory:{entities['product_id']}",
                tool_name="get_product",
                args={"product_id": str(entities["product_id"])},
            )
            if product_result.status == "OK" and isinstance(product_result.data, dict):
                sku_id = _first_sku_id(product_result.data)
        if not sku_id and entities.get("order_id"):
            order_result, order_data = await self._read_order(
                session, run, state, str(entities["order_id"]), logical_prefix="get_order_for_inventory"
            )
            if order_data is not None:
                sku_id = _first_sku_id(order_data)
        args = {"sku_id": str(sku_id)} if sku_id else {"page": 1, "page_size": 10}
        logical_key = str(sku_id) if sku_id else "list"
        result = await self._invoke_tool(
            session,
            run,
            state,
            logical_id=f"get_inventory:{logical_key}",
            tool_name="get_inventory",
            args=args,
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_read_failure(session, run, state, result=result, what="库存")
            return
        data = result.data
        if sku_id:
            on_hand = _pick(data, "on_hand", "onHand")
            reserved = _pick(data, "reserved")
            locked = _pick(data, "locked")
            available = _pick(data, "available", "available_qty", "sellable_qty")
            if available is None and all(isinstance(v, int) for v in (on_hand, reserved, locked)):
                available = on_hand - reserved - locked
            summary = _kv_text(
                [
                    ("SKU", sku_id),
                    ("在库", on_hand),
                    ("预占", reserved),
                    ("锁定", locked),
                    ("可用", available),
                ]
            )
        else:
            items = _pick(data, "items") or []
            count = len(items) if isinstance(items, list) else _pick(data, "total")
            summary = _kv_text([("库存条目数", count)])
        content = summary or "已查询库存信息，但当前返回中未包含可展示的库存字段。"
        await self._draft_and_request_send(
            session,
            run,
            state,
            ticket,
            intent="INVENTORY",
            content=f"您好，{content}",
            citations=[],
        )

    async def _handle_refund_return(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        ticket: dict[str, Any],
        entities: dict[str, Any],
        intent_result: IntentRecognitionResult,
    ) -> None:
        order_id = str(entities.get("order_id") or "")
        if not order_id:
            await self._finish_success(
                session,
                run,
                state,
                outcome="CLARIFICATION",
                content="请提供需要退款的订单号，以便我核对退款/退货资格与政策。",
            )
            return
        order_result, order_data = await self._read_order(session, run, state, order_id)
        if order_data is None:
            await self._finish_read_failure(session, run, state, result=order_result, what="订单")
            return
        latest = str(state.get("customer_workflow", {}).get("latest_user_message") or run.goal)
        policy_result, items, no_answer, conflict = await self._retrieve_knowledge(
            session,
            run,
            state,
            logical_prefix="search_policy_refund",
            tool_name="search_policy",
            query=f"退款 退货 {latest}",
        )
        if policy_result.status != "OK" or no_answer or conflict:
            await self._handle_knowledge_failure(
                session,
                run,
                state,
                result=policy_result,
                no_answer=no_answer,
                conflict=conflict,
                transfer_reason="refund_policy_unavailable",
            )
            return
        status = _order_status(order_data)
        if status == "PAID":
            refund_type = "REFUND_ONLY"
        elif status in {"SHIPPED", "DELIVERED", "COMPLETED"}:
            refund_type = "RETURN_REFUND"
        else:
            await self._finish_success(
                session,
                run,
                state,
                outcome="CLARIFICATION",
                content=f"订单当前状态为 {status or '未知'}，暂不支持自助发起退款/退货申请，请确认订单状态或联系人工客服。",
                citations=items,
            )
            return
        selected_items: list[str] = []
        for item in _order_items(order_data):
            refundable_qty = _pick(item, "refundable_quantity", "refundableQuantity")
            refundable_cents = _pick(item, "refundable_cents", "refundableCents")
            if isinstance(refundable_qty, int) and refundable_qty <= 0:
                continue
            if isinstance(refundable_cents, int) and refundable_cents <= 0:
                continue
            item_id = _pick(item, "order_item_id", "orderItemId", "id")
            if isinstance(item_id, str) and item_id.strip() and item_id not in selected_items:
                selected_items.append(item_id)
        if not selected_items:
            await self._finish_success(
                session,
                run,
                state,
                outcome="CLARIFICATION",
                content="当前订单没有可申请的退款/退货明细，请核对订单或联系人工客服。",
                citations=items,
            )
            return
        reason_code = _reason_code(latest)
        if reason_code not in _VALID_REASON_CODES:
            reason_code = "OTHER"
        propose_args = {
            "order_id": order_id,
            "refund_type": refund_type,
            "items": selected_items,
            "reason_code": reason_code,
        }
        proposal_digest = hashlib.sha256(
            json.dumps(propose_args, ensure_ascii=False, sort_keys=True).encode("utf-8")
        ).hexdigest()[:10]
        proposal_result = await self._invoke_tool(
            session,
            run,
            state,
            logical_id=f"propose_refund:{order_id}:{proposal_digest}",
            tool_name="propose_refund",
            args=propose_args,
        )
        cw = state.setdefault("customer_workflow", {})
        cw["order_id"] = order_id
        cw["refund_proposal_args"] = propose_args
        if proposal_result.status == "WAITING_HUMAN" and proposal_result.approval_id:
            approval_id = proposal_result.approval_id
            draft_content = f"您好，您的{ '退货退款' if refund_type == 'RETURN_REFUND' else '仅退款' }申请已提交审批，审批通过后将按流程处理，当前尚未退款。"
            draft_result = await self._create_draft_only(
                session,
                run,
                state,
                ticket,
                intent="REFUND_RETURN",
                content=draft_content,
                citations=items,
            )
            if draft_result is None:
                if run.status not in {"SUCCEEDED", "FAILED", "MANUAL", "CANCELLED"}:
                    await self._finish_manual(
                        session,
                        run,
                        state,
                        outcome="REFUND_PENDING_MANUAL",
                        message="退款审批提案已创建，但客服草稿未生成，已转人工跟进。",
                        error_code=None,
                        transfer=True,
                        transfer_reason="refund_draft_failed",
                    )
                return
            cw["proposal"] = {
                "approval_id": approval_id,
                "tool_name": "propose_refund",
                "action_type": "CREATE_REFUND",
                "order_id": order_id,
                "refund_type": refund_type,
                "items": selected_items,
                "reason_code": reason_code,
            }
            cw["pending_action"] = {
                "tool_name": "propose_refund",
                "call_id": _safe_call_id(f"propose_refund:{order_id}:{proposal_digest}"),
                "action_type": "CREATE_REFUND",
                "approval_id": approval_id,
                "approval_mode": "APPROVAL",
            }
            cw["stage"] = "WAITING_REFUND_APPROVAL"
            await self._enter_wait(
                session,
                run,
                state,
                tool_name="propose_refund",
                call_id=_safe_call_id(f"propose_refund:{order_id}:{proposal_digest}"),
                action_type="CREATE_REFUND",
                approval_id=approval_id,
                mode="APPROVAL",
                stage="WAITING_REFUND_APPROVAL",
            )
            return
        if proposal_result.status == "OK":
            draft_message = "您好，退款申请已受理，请以订单退款状态为准，当前尚未完成退款。"
            await self._draft_and_request_send(
                session, run, state, ticket, intent="REFUND_RETURN", content=draft_message, citations=items
            )
            return
        await self._finish_manual(
            session,
            run,
            state,
            outcome="REFUND_PROPOSAL_FAILED",
            message="退款申请未能提交审批，未创建任何退款或业务写入，已转人工处理。",
            error_code=proposal_result.error_code,
            transfer=True,
            transfer_reason="refund_proposal_failed",
        )

    async def _create_draft_only(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        ticket: dict[str, Any],
        *,
        intent: str,
        content: str,
        citations: list[dict[str, Any]],
    ) -> str | None:
        """Create a DRAFT reply without sending; returns message_id or None on failure."""
        ticket_id = str(ticket["ticket_id"])
        cw = state.setdefault("customer_workflow", {})
        state["citations"] = citations
        cw["citations"] = citations
        allowed = {str(name) for name in state.get("allowed_tools") or []}
        if "draft_customer_reply" not in allowed:
            return None
        draft_content = content + self._citation_footer(citations)
        draft_result = await self._invoke_tool(
            session,
            run,
            state,
            logical_id=f"draft:{ticket_id}:{_content_hash(draft_content)[:12]}",
            tool_name="draft_customer_reply",
            args={
                "ticket_id": ticket_id,
                "content": draft_content,
                "citations_json": _citations_payload(citations),
            },
        )
        if draft_result.status != "OK" or not isinstance(draft_result.data, dict):
            await self._finish_manual(
                session,
                run,
                state,
                outcome="DRAFT_FAILED",
                message="客服草稿创建失败，未发送任何消息，已转人工处理。",
                error_code=draft_result.error_code,
                transfer=True,
                transfer_reason="draft_failed",
            )
            return None
        draft_data = draft_result.data
        if isinstance(draft_data.get("message"), dict):
            draft_data = draft_data["message"]
        message_id = _pick(draft_data, "message_id", "id")
        if not isinstance(message_id, str) or not message_id.strip():
            await self._finish_manual(
                session,
                run,
                state,
                outcome="DRAFT_FAILED",
                message="客服草稿结果缺少消息标识，未发送任何消息，已转人工处理。",
                error_code=None,
                transfer=True,
                transfer_reason="draft_missing_message_id",
            )
            return None
        cw["draft"] = {
            "message_id": message_id.strip(),
            "content": draft_content,
            "content_hash": _content_hash(draft_content),
            "citations": citations,
            "citation_payload": _citations_payload(citations),
            "status": str(_pick(draft_data, "status") or "DRAFT").upper(),
            "intent": intent,
        }
        return message_id.strip()

    async def _handle_modify_address(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        ticket: dict[str, Any],
        entities: dict[str, Any],
        intent_result: IntentRecognitionResult,
    ) -> None:
        order_id = str(entities.get("order_id") or "")
        order_status = ""
        if order_id:
            order_result, order_data = await self._read_order(
                session, run, state, order_id, logical_prefix="get_order_for_address"
            )
            if order_data is not None:
                order_status = _order_status(order_data)
            elif order_result.status == "OK" and isinstance(order_result.data, dict):
                order_status = _order_status(order_result.data)
        latest = str(state.get("customer_workflow", {}).get("latest_user_message") or run.goal)
        _, items, _no_answer, conflict = await self._retrieve_knowledge(
            session,
            run,
            state,
            logical_prefix="search_policy_address",
            tool_name="search_policy",
            query=f"修改收货地址 {latest}",
        )
        if conflict:
            await self._handle_knowledge_failure(
                session,
                run,
                state,
                result=None,
                no_answer=False,
                conflict=True,
                transfer_reason="address_policy_conflict",
            )
            return
        if order_status in {"SHIPPED", "DELIVERED", "COMPLETED"}:
            content = (
                "您好，订单已发货或已完成，通常无法自助修改收货地址。"
                "如需协助请联系人工客服处理，本流程不会直接修改订单地址。"
            )
        else:
            content = (
                "您好，订单发货前可在订单详情页自行修改收货地址；"
                "若页面无法修改，请联系人工客服协助。本流程不会直接修改订单地址。"
            )
        if items:
            content = content + " 具体规则请参考以下政策依据。"
        await self._draft_and_request_send(
            session,
            run,
            state,
            ticket,
            intent="MODIFY_ADDRESS",
            content=content,
            citations=items,
        )

    async def _handle_complaint(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        ticket: dict[str, Any],
        entities: dict[str, Any],
        intent_result: IntentRecognitionResult,
    ) -> None:
        latest = str(state.get("customer_workflow", {}).get("latest_user_message") or run.goal)
        result, items, no_answer, conflict = await self._retrieve_knowledge(
            session,
            run,
            state,
            logical_prefix="search_sop_complaint",
            tool_name="search_sop",
            query=f"投诉 处理规范 {latest}",
        )
        if not conflict and no_answer:
            result, items, no_answer, conflict = await self._retrieve_knowledge(
                session,
                run,
                state,
                logical_prefix="search_policy_complaint",
                tool_name="search_policy",
                query=f"投诉 客服 处理 {latest}",
            )
        if result.status != "OK" or no_answer or conflict:
            await self._handle_knowledge_failure(
                session,
                run,
                state,
                result=result,
                no_answer=no_answer,
                conflict=conflict,
                transfer_reason="complaint_policy_unavailable",
            )
            return
        content = "您好，非常抱歉给您带来不好的体验，我们已记录您的投诉，将按客服规范核实处理。"
        await self._draft_and_request_send(
            session, run, state, ticket, intent="COMPLAINT", content=content, citations=items
        )

    async def _handle_urgent(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        ticket: dict[str, Any],
        entities: dict[str, Any],
        intent_result: IntentRecognitionResult,
    ) -> None:
        latest = str(state.get("customer_workflow", {}).get("latest_user_message") or run.goal)
        result, items, no_answer, conflict = await self._retrieve_knowledge(
            session,
            run,
            state,
            logical_prefix="search_sop_urgent",
            tool_name="search_sop",
            query=f"催单 加急 处理 {latest}",
        )
        if not conflict and no_answer:
            result, items, no_answer, conflict = await self._retrieve_knowledge(
                session,
                run,
                state,
                logical_prefix="search_policy_urgent",
                tool_name="search_policy",
                query=f"催单 加急 处理 {latest}",
            )
        if result.status != "OK" or no_answer or conflict:
            await self._handle_knowledge_failure(
                session,
                run,
                state,
                result=result,
                no_answer=no_answer,
                conflict=conflict,
                transfer_reason="urgent_policy_unavailable",
            )
            return
        content = "您好，已收到您的催单/加急请求，我们会按加急处理规范尽快协调跟进，请留意订单与物流更新。"
        await self._draft_and_request_send(
            session, run, state, ticket, intent="URGENT", content=content, citations=items
        )

    async def _handle_human(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        ticket: dict[str, Any],
        entities: dict[str, Any],
        intent_result: IntentRecognitionResult,
    ) -> None:
        await self._finish_manual(
            session,
            run,
            state,
            outcome="TRANSFERRED_TO_HUMAN",
            message="已收到您的转人工请求。",
            error_code=None,
            transfer=True,
            transfer_reason="user_requested_human",
        )
