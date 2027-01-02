"""DB-lease runtime worker and minimal real agent loop (T21)."""
from __future__ import annotations

import asyncio
import json
import logging
import re
from datetime import timedelta
from typing import Any

from sqlalchemy import select, text
from sqlalchemy.orm import Session, sessionmaker

from app.context.context_manager import SYSTEM_PROMPT_VERSION, ContextManager
from app.core.errors import ErrorCode
from app.core.ids import new_uuid7_str
from app.memory.service import MemoryService
from app.model_gateway.contracts import ModelCallMetadata, ModelRequest
from app.model_gateway.errors import ModelCallError
from app.model_gateway.gateway import ModelGateway
from app.models.entities import (
    AgentModelCall,
    AgentRun,
    AgentRunCredential,
    AgentRunWait,
    AgentToolCall,
)
from app.observability.context import bind_context
from app.observability.logging import log_event
from app.observability.redaction import redact_value
from app.policy.policy import canonical_args_hash
from app.intent.recognizer import IntentRecognizer, create_intent_recognizer
from app.rag.embeddings import create_embedder
from app.rag.knowledge_service import KnowledgeService
from app.rag.reranker import create_reranker
from app.rag.vector_store import create_vector_store
from app.skills.resolver import SkillResolver, create_default_skill_resolver
from app.tools.registry import tool_domain
from app.workflows.registry import WorkflowRegistry, create_default_workflow_registry
from app.runtime.credentials import TokenCipher, token_cipher_from_settings
from app.runtime.state_machine import WAITING_STATES, is_terminal
from app.runtime.time_utils import isoformat_utc, utc_now
from app.runtime.transitions import (
    append_event,
    get_latest_checkpoint,
    latest_state,
    lock_run,
    save_checkpoint,
    set_lease_metadata,
    transition_run,
)
from app.tools.contracts import ToolGatewayResult
from app.tools.gateway import ToolGateway
from app.tools.java_client import JavaClientError, JavaInternalClient
from app.tools.native import KnowledgeServiceRetriever, NativeToolExecutor
from app.tools.registry import ToolRegistry
from app.tools.store import SessionToolCallStore

logger = logging.getLogger("shopops.runtime")

_COMPLETION_CLAIM_MARKERS = (
    "已发布", "已上架", "已退款", "已补偿", "已调整", "已修改", "已暂停", "已恢复", "已执行", "已发送",
)
_NEGATION_PREFIXES = ("不", "未", "无", "禁止", "不能", "不可", "不得", "没有", "尚未", "无需", "避免", "切勿")


def _has_ungrounded_completion_claim(text: str, state: dict[str, Any]) -> bool:
    """Detect affirmative completion claims when no write action or approval execution occurred."""
    if not text:
        return False
    executed = state.get("executed_actions") or []
    last_event = state.get("last_resume_event")
    resume_executed = isinstance(last_event, dict) and last_event.get("event_type") == "approval.executed"
    if executed or resume_executed:
        return False
    for clause in re.split(r"[，,。；;！？!?\n]+", text):
        for marker in _COMPLETION_CLAIM_MARKERS:
            pos = clause.find(marker)
            while pos >= 0:
                prefix = clause[:pos]
                if not any(neg in prefix for neg in _NEGATION_PREFIXES):
                    return True
                pos = clause.find(marker, pos + len(marker))
    return False


class RuntimeWorker:
    def __init__(
        self,
        *,
        settings: Any,
        session_factory: sessionmaker[Session],
        registry: ToolRegistry,
        java_client: JavaInternalClient | Any,
        model_gateway: ModelGateway,
        token_cipher: TokenCipher | None = None,
        native_executor: NativeToolExecutor | None = None,
        context_manager: ContextManager | None = None,
        knowledge_service: Any = None,
        skill_resolver: SkillResolver | None = None,
        intent_recognizer: IntentRecognizer | None = None,
        workflow_registry: WorkflowRegistry | None = None,
        worker_id: str | None = None,
    ) -> None:
        self.settings = settings
        self.session_factory = session_factory
        self.registry = registry
        self.java_client = java_client
        self.model_gateway = model_gateway
        self.token_cipher = token_cipher or token_cipher_from_settings(settings)
        self.knowledge_service = knowledge_service or KnowledgeService(
            settings=settings,
            session_factory=session_factory,
            embedder=create_embedder(settings),
            reranker=create_reranker(settings),
            vector_store=create_vector_store(settings),
        )
        self.native_executor = native_executor or NativeToolExecutor(
            KnowledgeServiceRetriever(self.knowledge_service),
            rag_default_top_k=getattr(settings, "rag_top_k", 8),
        )
        self.context_manager = context_manager or ContextManager()
        self.skill_resolver = skill_resolver or create_default_skill_resolver(registry)
        if intent_recognizer is not None:
            self.intent_recognizer = intent_recognizer
        elif getattr(self.knowledge_service, "embedder", None) is not None:
            self.intent_recognizer = create_intent_recognizer(
                settings, embedder=self.knowledge_service.embedder
            )
        else:
            self.intent_recognizer = create_intent_recognizer(settings, embedder=create_embedder(settings))
        self.workflow_registry = workflow_registry or create_default_workflow_registry()
        self.worker_id = worker_id or f"worker-{new_uuid7_str()}"

    def _load_conversation_history(
        self,
        session: Session,
        run: AgentRun,
        *,
        limit_runs: int = 6,
    ) -> list[dict[str, str]]:
        """Load bounded prior turns from the same store and conversation_id."""
        if not run.conversation_id:
            return []
        conditions = [
            AgentRun.store_id == run.store_id,
            AgentRun.conversation_id == run.conversation_id,
            AgentRun.parent_run_id.is_(None),
            AgentRun.id != run.id,
        ]
        if run.created_at is not None:
            conditions.append(AgentRun.created_at <= run.created_at)
        prior_runs = list(
            session.execute(
                select(AgentRun)
                .where(*conditions)
                .order_by(AgentRun.created_at.desc(), AgentRun.id.desc())
                .limit(limit_runs)
            ).scalars().all()
        )
        prior_runs.reverse()
        turns: list[dict[str, str]] = []
        for prior in prior_runs:
            if prior.goal and prior.goal.strip():
                turns.append({"role": "user", "content": prior.goal.strip()})
            prior_state = latest_state(session, prior.id)
            summary = prior_state.get("result_summary") if isinstance(prior_state.get("result_summary"), dict) else {}
            answer = (
                summary.get("content")
                or summary.get("final_response")
                or summary.get("answer")
                or summary.get("summary")
                or prior.error_message
                or prior.terminal_reason
                or ""
            )
            if isinstance(answer, str) and answer.strip():
                turns.append({"role": "assistant", "content": answer.strip()})
        return turns

    # ------------------------------------------------------------------ claim
    def claim_next_run(self) -> str | None:
        now_epoch = utc_now().timestamp()
        lease_until = now_epoch + float(self.settings.agent_active_timeout_seconds)
        with self.session_factory() as session:
            session.begin()
            candidate_id = session.execute(
                text(
                    """
                    SELECT id FROM agent_runs
                    WHERE parent_run_id IS NULL
                      AND (
                           (status = 'PENDING')
                           OR (
                               status IN ('RUNNING', 'RESUMING')
                               AND COALESCE(
                                   CAST(
                                       JSON_UNQUOTE(
                                           (
                                               SELECT JSON_EXTRACT(c.state_json, '$.lease_until_epoch')
                                               FROM agent_checkpoints c
                                               WHERE c.run_id = agent_runs.id
                                               ORDER BY c.version DESC
                                               LIMIT 1
                                           )
                                       ) AS DECIMAL(20, 6)
                                   ),
                                   0
                               ) <= :now_epoch
                           )
                       )
                      AND (
                          agent_runs.conversation_id IS NULL
                          OR NOT EXISTS (
                              SELECT 1 FROM agent_runs active_r
                              WHERE active_r.store_id = agent_runs.store_id
                                AND active_r.conversation_id = agent_runs.conversation_id
                                AND active_r.parent_run_id IS NULL
                                AND active_r.id <> agent_runs.id
                                AND active_r.status IN ('RUNNING', 'RESUMING')
                          )
                      )
                    ORDER BY created_at ASC, id ASC
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED
                    """
                ),
                {"now_epoch": now_epoch},
            ).scalar_one_or_none()
            if candidate_id is None:
                session.rollback()
                return None
            run = lock_run(session, str(candidate_id))
            if run is None or is_terminal(run.status):
                session.rollback()
                return None
            state = latest_state(session, run.id)
            if run.status == "PENDING":
                new_state = {
                    "lease_owner": self.worker_id,
                    "lease_until_epoch": lease_until,
                    "heartbeat_at_epoch": now_epoch,
                    "active_started_at_epoch": now_epoch,
                }
                transition_run(
                    session,
                    run,
                    "RUNNING",
                    payload={"trigger": "worker_claim", "worker_id": self.worker_id},
                    node="running",
                    state=new_state,
                    progress=max(run.progress, 5),
                    clear_lease=False,
                )
            elif run.status == "RESUMING":
                new_state = {
                    "lease_owner": self.worker_id,
                    "lease_until_epoch": lease_until,
                    "heartbeat_at_epoch": now_epoch,
                    "active_started_at_epoch": now_epoch,
                }
                transition_run(
                    session,
                    run,
                    "RUNNING",
                    payload={"trigger": "resume_validation_passed", "worker_id": self.worker_id},
                    node="running",
                    state=new_state,
                    progress=max(run.progress, 5),
                    clear_lease=False,
                )
            else:
                # Lease-expired RUNNING reclaim (same state, refresh lease metadata).
                set_lease_metadata(
                    session,
                    run,
                    lease_owner=self.worker_id,
                    lease_until_epoch=lease_until,
                    heartbeat=True,
                )
                checkpoint = get_latest_checkpoint(session, run.id)
                if checkpoint is not None:
                    state = dict(checkpoint.state_json or {})
                    if not state.get("active_started_at_epoch"):
                        state["active_started_at_epoch"] = now_epoch
                        checkpoint.state_json = redact_value(state)
                        checkpoint.updated_at = utc_now()
                append_event(
                    session,
                    run_id=run.id,
                    event_type="agent.step",
                    payload={"trigger": "lease_reclaim", "worker_id": self.worker_id},
                )
                session.flush()
            session.commit()
            return run.id

    async def run_once(self) -> str | None:
        run_id = self.claim_next_run()
        if run_id is None:
            return None
        await self.process_run(run_id)
        return run_id

    # -------------------------------------------------------------- heartbeat
    def _lease_state(self, now=None) -> dict[str, Any]:
        now_epoch = (now or utc_now()).timestamp()
        return {
            "lease_owner": self.worker_id,
            "lease_until_epoch": now_epoch + float(self.settings.agent_active_timeout_seconds),
            "heartbeat_at_epoch": now_epoch,
        }

    def _heartbeat(self, session: Session, run: AgentRun, state: dict[str, Any]) -> None:
        now = utc_now()
        state.update(self._lease_state(now))
        checkpoint = get_latest_checkpoint(session, run.id)
        if checkpoint is not None:
            checkpoint.state_json = redact_value(state)
            checkpoint.updated_at = now
        run.updated_at = now
        session.flush()

    # -------------------------------------------------------------- failures
    def _terminate(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        target_status: str,
        terminal_reason: str,
        error_code: str | None,
        error_message: str | None,
        payload: dict[str, Any] | None = None,
    ) -> None:
        if is_terminal(run.status):
            return
        state = dict(state)
        state.update({"lease_owner": None, "lease_until_epoch": None})
        if run.status == "PENDING":
            transition_run(
                session,
                run,
                "RUNNING",
                payload={"trigger": "worker_claim"},
                node="running",
                state=state,
                clear_lease=True,
            )
        if run.status == "RESUMING":
            transition_run(
                session,
                run,
                "RUNNING",
                payload={"trigger": "resume_validation"},
                node="running",
                state=state,
                clear_lease=True,
            )
        if run.status == "VERIFYING" and target_status == "RESUMING":
            target_status = "FAILED"
        if run.status in WAITING_STATES:
            # Strict state machine: WAITING_* can only go to RESUMING/MANUAL/CANCELLED.
            target_status = "MANUAL"
            if terminal_reason not in {
                "MANUAL_TAKEOVER",
                "DELEGATION_EXPIRED",
                "TIMEOUT",
                "APPROVAL_EXPIRED",
                "APPROVAL_REJECTED",
                "APPROVAL_REVISION_REQUESTED",
            }:
                terminal_reason = "MANUAL_TAKEOVER"
        transition_run(
            session,
            run,
            target_status,
            payload=payload or {},
            node=target_status.lower(),
            state=state,
            terminal_reason=terminal_reason,
            error_code=error_code,
            error_message=error_message,
            clear_lease=True,
        )
        session.commit()
        log_event(
            logger,
            logging.WARNING,
            "run.terminated",
            "run reached terminal state",
            run_id=run.id,
            trace_id=run.trace_id,
            status=target_status,
            error_type=error_code,
        )

    def _fail(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        terminal_reason: str,
        error_code: str | None,
        message: str,
        target_status: str = "FAILED",
    ) -> None:
        self._terminate(
            session,
            run,
            state,
            target_status=target_status,
            terminal_reason=terminal_reason,
            error_code=error_code,
            error_message=message,
        )

    # ---------------------------------------------------------------- persist
    def _record_model_call(
        self,
        session: Session,
        run: AgentRun,
        *,
        step_no: int,
        metadata: ModelCallMetadata,
        agent_name: str | None,
    ) -> None:
        now = utc_now()
        row = AgentModelCall(
            id=new_uuid7_str(),
            run_id=run.id,
            step_no=step_no,
            agent_name=agent_name,
            provider=metadata.provider,
            model=metadata.model,
            purpose=metadata.purpose,
            prompt_version=metadata.prompt_version,
            request_id=metadata.request_id,
            input_tokens=metadata.input_tokens,
            output_tokens=metadata.output_tokens,
            cost_microcents=metadata.cost_microcents,
            latency_ms=metadata.latency_ms,
            status=metadata.status,
            error_code=metadata.error_code,
            created_at=now,
            updated_at=now,
        )
        session.add(row)
        if metadata.status == "OK":
            run.token_input += metadata.input_tokens
            run.token_output += metadata.output_tokens
            run.cost_microcents += metadata.cost_microcents
        run.updated_at = now
        session.flush()

    # ------------------------------------------------------------ recovery
    def _apply_resume_context(self, state: dict[str, Any]) -> None:
        messages = state.get("messages")
        if not isinstance(messages, list):
            messages = []
            state["messages"] = messages
        resume_event = state.get("resume_event")
        waiting_call = state.get("waiting_tool_call")
        if isinstance(resume_event, dict) and resume_event:
            state["last_resume_event"] = redact_value(resume_event)
        if isinstance(waiting_call, dict):
            call_id = str(waiting_call.get("call_id") or "")
            tool_name = str(waiting_call.get("tool_name") or "")
            event_type = ""
            event_payload: dict[str, Any] = {}
            if isinstance(resume_event, dict):
                event_type = str(resume_event.get("event_type") or "")
                payload = resume_event.get("payload")
                if isinstance(payload, dict):
                    event_payload = payload
            content: dict[str, Any]
            if event_type == "approval.executed":
                content = {
                    "status": "OK",
                    "event_type": event_type,
                    "action_type": event_payload.get("action_type"),
                    "biz_type": event_payload.get("biz_type"),
                    "biz_id": event_payload.get("biz_id"),
                    "message": "审批动作已执行",
                }
            elif event_type == "approval.execution_failed":
                content = {
                    "status": "FAILED",
                    "event_type": event_type,
                    "error_code": event_payload.get("error_type") or ErrorCode.APPROVAL_EXECUTION_FAILED.value,
                    "message": str(event_payload.get("error_message") or "审批动作执行失败"),
                }
            elif event_type in {"approval.decided", "approval.expired"}:
                decision = str(event_payload.get("status") or ("EXPIRED" if event_type == "approval.expired" else ""))
                if decision == "REJECTED":
                    content = {"status": "REJECTED", "event_type": event_type, "approval_status": decision, "message": "审批已拒绝"}
                elif decision == "REVISION_REQUESTED":
                    content = {"status": "REJECTED", "event_type": event_type, "approval_status": decision, "error_code": ErrorCode.APPROVAL_REVISION_REQUESTED.value, "message": "审批要求修改"}
                elif decision in {"EXPIRED", "CANCELLED"}:
                    content = {"status": "REJECTED", "event_type": event_type, "approval_status": decision, "error_code": ErrorCode.APPROVAL_EXPIRED.value, "message": "审批已过期或取消"}
                else:
                    content = {"status": "OK", "event_type": event_type, "approval_status": decision or "APPROVED", "action_type": event_payload.get("action_type"), "message": "审批决定已记录"}
            elif event_type == "manual.resume":
                content = {"status": "WAITING_HUMAN", "event_type": event_type, "message": "人工恢复，未自动执行原动作"}
            elif event_type == "wait.expired":
                content = {"status": "TIMEOUT", "event_type": event_type, "message": "等待已超时"}
            elif event_type:
                content = {
                    "status": "EVENT_RECEIVED",
                    "event_type": event_type,
                    "payload": event_payload,
                    "message": "等待事件已到达",
                }
            else:
                content = {"status": "OK", "event_type": "resume", "message": "run resumed"}
            messages.append(
                {
                    "role": "tool",
                    "name": tool_name,
                    "tool_call_id": call_id,
                    "content": json.dumps(redact_value(content), ensure_ascii=False, sort_keys=True),
                }
            )
            state["waiting_tool_call"] = None
            state["pending_approval"] = None
            state["pending_wait"] = None
            state["resume_event"] = None
        elif isinstance(resume_event, dict) and resume_event:
            event_type = str(resume_event.get("event_type") or "resume")
            payload = resume_event.get("payload") if isinstance(resume_event.get("payload"), dict) else {}
            messages.append(
                {
                    "role": "user",
                    "content": json.dumps(
                        redact_value({"event_type": event_type, "payload": payload, "source": resume_event.get("source") or "event"}),
                        ensure_ascii=False,
                        sort_keys=True,
                    ),
                }
            )
            state["resume_event"] = None
            state["pending_wait"] = None

    # --------------------------------------------------------------- execute
    async def process_run(self, run_id: str) -> None:
        with self.session_factory() as session:
            run = session.get(AgentRun, run_id)
            if run is None or is_terminal(run.status) or run.parent_run_id is not None:
                return
            with bind_context(
                trace_id=run.trace_id,
                run_id=run.id,
                user_id=run.user_id,
                store_id=run.store_id,
                agent_name=run.agent_name,
            ):
                await self._execute_run(session, run)

    async def _execute_run(self, session: Session, run: AgentRun) -> None:
        if run.parent_run_id is not None:
            return
        state = latest_state(session, run.id)
        credential = session.execute(
            select(AgentRunCredential).where(AgentRunCredential.run_id == run.id)
        ).scalar_one_or_none()
        now = utc_now()
        if credential is None:
            self._fail(
                session, run, state,
                terminal_reason="DELEGATION_EXPIRED",
                error_code=ErrorCode.DELEGATION_EXPIRED.value,
                message="run delegation credential is missing",
            )
            return
        if credential.token_expires_at <= now:
            self._fail(
                session, run, state,
                terminal_reason="DELEGATION_EXPIRED",
                error_code=ErrorCode.DELEGATION_EXPIRED.value,
                message="run delegation credential has expired",
            )
            return
        try:
            delegated_token = self.token_cipher.decrypt(credential.token_ciphertext)
        except Exception:
            self._fail(
                session, run, state,
                terminal_reason="MANUAL_TAKEOVER",
                error_code=ErrorCode.INTERNAL_ERROR.value,
                message="run credential could not be decrypted",
                target_status="MANUAL",
            )
            return

        # Recovery validation: store membership is still active.
        try:
            decision = await self.java_client.check_authz(
                user_id=run.user_id,
                store_id=run.store_id,
                trace_id=run.trace_id,
            )
        except JavaClientError as exc:
            self._fail(
                session, run, state,
                terminal_reason="MANUAL_TAKEOVER",
                error_code=exc.code.value,
                message="store authorization check failed during recovery",
                target_status="MANUAL",
            )
            return
        if not decision.allowed:
            self._fail(
                session, run, state,
                terminal_reason="MANUAL_TAKEOVER",
                error_code=ErrorCode.CROSS_STORE_ACCESS.value,
                message="user is no longer authorized for the run store",
                target_status="MANUAL",
            )
            return
        if decision.roles:
            state["roles"] = list(decision.roles)

        # Seed lease metadata into state for this execution.
        state.update(self._lease_state())
        if not state.get("active_started_at_epoch"):
            state["active_started_at_epoch"] = now.timestamp()
        self._apply_resume_context(state)

        gateway = ToolGateway(
            registry=self.registry,
            java_client=self.java_client,
            native_executor=self.native_executor,
            call_store=SessionToolCallStore(session),
        )
        if run.execution_mode == "MULTI" and run.parent_run_id is None:
            from app.multi_agent.workflow import MultiAgentWorkflow

            if not run.agent_name:
                run.agent_name = "supervisor"
                run.updated_at = utc_now()
                state["agent_name"] = "supervisor"
            await MultiAgentWorkflow(self).run(session, run, state, delegated_token, credential)
            return
        workflow_entry = self.workflow_registry.match(run.goal, state)
        if workflow_entry is not None and workflow_entry.name != "general":
            state["workflow"] = workflow_entry.name
            state.setdefault("execution_routing_reason", state.get("routing_reason"))
            if workflow_entry.name != "mcp":
                state["routing_reason"] = f"workflow_route:{workflow_entry.name}"
            state["execution_mode"] = run.execution_mode
            if workflow_entry.handler is not None:
                await workflow_entry.handler(self, session, run, state, delegated_token, credential)
                return
            workflow_cls = None
            if workflow_entry.name == "customer_service":
                from app.workflows.customer_service import CustomerServiceWorkflow
                workflow_cls = CustomerServiceWorkflow
            elif workflow_entry.name == "product_ops":
                from app.workflows.product import ProductWorkflow
                workflow_cls = ProductWorkflow
            elif workflow_entry.name == "inventory_ops":
                from app.workflows.inventory import InventoryWorkflow
                workflow_cls = InventoryWorkflow
            elif workflow_entry.name == "ads_ops":
                from app.workflows.ads import AdsWorkflow
                workflow_cls = AdsWorkflow
            elif workflow_entry.name == "anomaly_ops":
                from app.workflows.anomaly import AnomalyWorkflow
                workflow_cls = AnomalyWorkflow
            elif workflow_entry.name == "marketing_ops":
                from app.workflows.marketing import MarketingWorkflow
                workflow_cls = MarketingWorkflow
            elif workflow_entry.name == "mcp":
                from app.workflows.mcp_resume import McpResumeWorkflow
                workflow_cls = McpResumeWorkflow
            if workflow_cls is not None:
                await workflow_cls(self).run(
                    session, run, state, delegated_token, credential
                )
                return

        while True:
            now = utc_now()
            # Lifecycle / timeout checks.
            max_run_hours = int(self.settings.agent_max_run_hours)
            if run.created_at is not None and now - run.created_at > timedelta(hours=max_run_hours):
                self._fail(
                    session, run, state,
                    terminal_reason="TIMEOUT",
                    error_code=ErrorCode.INTERNAL_ERROR.value,
                    message="run exceeded maximum lifecycle duration",
                )
                return
            active_started = state.get("active_started_at_epoch")
            if isinstance(active_started, (int, float)):
                if now.timestamp() - float(active_started) > float(self.settings.agent_active_timeout_seconds):
                    self._fail(
                        session, run, state,
                        terminal_reason="TIMEOUT",
                        error_code=ErrorCode.INTERNAL_ERROR.value,
                        message="run exceeded active execution timeout",
                    )
                    return

            step_count = int(state.get("step_count") or 0)
            if step_count >= int(self.settings.agent_max_steps):
                self._fail(
                    session, run, state,
                    terminal_reason="BUDGET_EXCEEDED",
                    error_code=ErrorCode.INTERNAL_ERROR.value,
                    message="run exceeded agent_max_steps",
                )
                return
            total_tokens = run.token_input + run.token_output
            if total_tokens >= int(self.settings.agent_max_tokens) or run.cost_microcents >= int(
                self.settings.agent_max_cost_microcents
            ):
                self._fail(
                    session, run, state,
                    terminal_reason="BUDGET_EXCEEDED",
                    error_code=ErrorCode.INTERNAL_ERROR.value,
                    message="run exceeded token or cost budget",
                )
                return

            roles = state.get("roles") if isinstance(state.get("roles"), list) else []
            available_tools = self.registry.filter_tools(roles)
            state_allowed_tools = state.get("allowed_tools")
            if state_allowed_tools is not None:
                allowed_set = {str(name) for name in state_allowed_tools}
                available_tools = [tool for tool in available_tools if tool.name in allowed_set]
            else:
                # Dynamic per-domain tool schema pruning (Item 7): cut ~60-75% prompt tokens
                # on single/focused-domain runs while preserving safe cross-domain read helpers.
                raw_domains = state.get("domains") or state.get("routing_domains")
                if isinstance(raw_domains, list) and raw_domains:
                    known_domains = {
                        str(d).upper()
                        for d in raw_domains
                        if str(d).upper() in {"PRODUCT", "INVENTORY", "ADS", "SUPPORT", "ANOMALY", "MARKETING", "AFTERSALES"}
                    }
                    if known_domains:
                        shared_helpers = {"get_product", "list_products", "search_policy", "search_sop"}
                        pruned = [
                            tool
                            for tool in available_tools
                            if tool_domain(tool.name) in known_domains or tool.name in shared_helpers
                        ]
                        if pruned:
                            available_tools = pruned
            model_tools = self.registry.model_tool_definitions(available_tools)
            memories = MemoryService(session).list_active(store_id=run.store_id, limit=10)
            conversation_history = self._load_conversation_history(session, run, limit_runs=6)
            messages = self.context_manager.build_messages(
                goal=run.goal,
                state=state,
                memories=[row.content for row in memories],
                conversation_history=conversation_history,
            )
            request = ModelRequest(
                run_id=run.id,
                step_no=step_count,
                purpose="agent",
                prompt_version=SYSTEM_PROMPT_VERSION,
                messages=messages,
                tools=model_tools,
            )
            self._heartbeat(session, run, state)
            session.commit()

            step_index = step_count
            state["step_count"] = step_count + 1
            try:
                response = await self.model_gateway.complete(request)
            except ModelCallError as exc:
                metadata = exc.metadata
                if metadata is None:
                    provider = getattr(self.model_gateway.provider, "name", "unknown")
                    model = getattr(self.model_gateway.provider, "model_name", "unknown") or "unknown"
                    metadata = ModelCallMetadata(
                        provider=str(provider),
                        model=str(model),
                        purpose="agent",
                        step_no=step_index,
                        prompt_version=SYSTEM_PROMPT_VERSION,
                        status="FAILED",
                        error_code=exc.code.value,
                    )
                self._record_model_call(
                    session, run,
                    step_no=step_index,
                    metadata=metadata,
                    agent_name=run.agent_name,
                )
                self._fail(
                    session, run, state,
                    terminal_reason="MODEL_FAILED",
                    error_code=exc.code.value,
                    message=exc.message if hasattr(exc, "message") else str(exc),
                )
                return

            self._record_model_call(
                session, run,
                step_no=step_index,
                metadata=response.metadata,
                agent_name=run.agent_name,
            )
            # Budget checks after usage is accounted.
            if run.token_input + run.token_output > int(self.settings.agent_max_tokens) or run.cost_microcents > int(
                self.settings.agent_max_cost_microcents
            ):
                self._fail(
                    session, run, state,
                    terminal_reason="BUDGET_EXCEEDED",
                    error_code=ErrorCode.INTERNAL_ERROR.value,
                    message="run exceeded token or cost budget",
                )
                return

            messages_history = state.get("messages")
            if not isinstance(messages_history, list):
                messages_history = []
                state["messages"] = messages_history

            if response.tool_calls:
                summary_content = response.content or "调用工具: " + ", ".join(tc.name for tc in response.tool_calls)
                messages_history.append({"role": "assistant", "content": summary_content})
                aborted = False
                # A5: Parallelize batches where every call is a registered read-only tool.
                # Concurrent HTTP runs with call_store=None; DB ToolCall/Event writes stay
                # sequential on the main SQLAlchemy Session to keep transactions race-free.
                batch_tools = [self.registry.get(tc.name) for tc in response.tool_calls]
                can_parallel_read = (
                    len(response.tool_calls) >= 2
                    and all(tool is not None and tool.access_type == "read" for tool in batch_tools)
                )
                if can_parallel_read:
                    threshold = int(self.settings.agent_loop_detection_threshold)
                    max_calls = int(self.settings.agent_max_tool_calls)
                    prepared: list[tuple[Any, Any, dict[str, Any], str]] = []
                    for tool_call, tool in zip(response.tool_calls, batch_tools):
                        tool_name = tool_call.name
                        args = dict(tool_call.arguments or {})
                        args_hash = canonical_args_hash(args)
                        signature = f"{tool_name}:{args_hash}"
                        if state.get("last_tool_signature") == signature:
                            repeat_count = int(state.get("repeat_count") or 0) + 1
                        else:
                            repeat_count = 1
                        state["last_tool_signature"] = signature
                        state["repeat_count"] = repeat_count
                        if repeat_count >= threshold:
                            self._fail(
                                session, run, state,
                                terminal_reason="LOOP_DETECTED",
                                error_code=ErrorCode.INTERNAL_ERROR.value,
                                message="repeated identical tool call detected",
                                target_status="MANUAL",
                            )
                            aborted = True
                            break
                        if int(state.get("tool_call_count") or 0) + len(prepared) >= max_calls:
                            self._fail(
                                session, run, state,
                                terminal_reason="BUDGET_EXCEEDED",
                                error_code=ErrorCode.INTERNAL_ERROR.value,
                                message="run exceeded agent_max_tool_calls",
                            )
                            aborted = True
                            break
                        prepared.append((tool_call, tool, args, args_hash))
                        append_event(
                            session,
                            run_id=run.id,
                            event_type="tool.call",
                            payload={
                                "step_no": step_index,
                                "call_id": tool_call.call_id,
                                "tool_name": tool_name,
                                "args_hash": args_hash,
                                "access_type": "read",
                                "parallel": True,
                            },
                        )
                    if aborted:
                        return
                    self._heartbeat(session, run, state)
                    session.commit()
                    # Explicitly strip call_store so coroutines never share the SQLAlchemy Session.
                    parallel_gateway = gateway.with_call_store(None)
                    coros = [
                        parallel_gateway.invoke(
                            run_id=run.id,
                            step_no=step_index,
                            call_id=tc.call_id,
                            tool_name=tc.name,
                            args=tc_args,
                            delegated_token=delegated_token,
                            caller_roles=roles,
                            trace_id=run.trace_id,
                            agent_name=run.agent_name,
                            store_id=run.store_id,
                            user_id=run.user_id,
                            credential_expires_at=credential.token_expires_at,
                            allowed_tools=state.get("allowed_tools"),
                            call_store=None,
                        )
                        for tc, _t, tc_args, _h in prepared
                    ]
                    started_batch = utc_now()
                    parallel_results = await asyncio.gather(*coros)
                    call_store = SessionToolCallStore(session)
                    for (tc, _t, tc_args, tc_hash), result in zip(prepared, parallel_results):
                        now_item = utc_now()
                        call_id_db = new_uuid7_str()
                        from app.tools.contracts import StoredToolCall

                        call_store.insert_call(
                            StoredToolCall(
                                id=call_id_db,
                                run_id=run.id,
                                step_no=step_index,
                                agent_name=run.agent_name,
                                tool_name=tc.name,
                                call_id=tc.call_id,
                                idempotency_key=f"{run.id}:{tc.call_id}",
                                args_hash=tc_hash,
                                args_json_redacted=redact_value(tc_args),
                                result_json_redacted=None,
                                status="IN_PROGRESS",
                                error_code=None,
                                approval_id=None,
                                duration_ms=None,
                                finished_at=None,
                                created_at=started_batch,
                                updated_at=started_batch,
                            )
                        )
                        call_store.finish_call(
                            call_id_db,
                            status=result.status,
                            result_json_redacted={
                                "data": redact_value(result.data),
                                "error_code": result.error_code,
                                "approval_id": result.approval_id,
                                "message": result.message,
                            },
                            error_code=result.error_code,
                            approval_id=result.approval_id,
                            duration_ms=result.duration_ms,
                            finished_at=now_item,
                            updated_at=now_item,
                        )
                        state["tool_call_count"] = int(state.get("tool_call_count") or 0) + 1
                        append_event(
                            session,
                            run_id=run.id,
                            event_type="tool.result",
                            payload={
                                "step_no": step_index,
                                "call_id": tc.call_id,
                                "tool_name": tc.name,
                                "status": result.status,
                                "error_code": result.error_code,
                                "duration_ms": result.duration_ms,
                                "parallel": True,
                            },
                        )
                        if result.status == "OK":
                            messages_history.append(
                                {
                                    "role": "tool",
                                    "name": tc.name,
                                    "tool_call_id": tc.call_id,
                                    "content": json.dumps(
                                        {"status": "OK", "data": redact_value(result.data)},
                                        ensure_ascii=False,
                                        sort_keys=True,
                                    ),
                                }
                            )
                        else:
                            messages_history.append(
                                {
                                    "role": "tool",
                                    "name": tc.name,
                                    "tool_call_id": tc.call_id,
                                    "content": json.dumps(
                                        {
                                            "status": result.status,
                                            "error_code": result.error_code,
                                            "message": result.message,
                                        },
                                        ensure_ascii=False,
                                        sort_keys=True,
                                    ),
                                }
                            )
                            if result.error_code == ErrorCode.DELEGATION_EXPIRED.value:
                                self._fail(
                                    session, run, state,
                                    terminal_reason="DELEGATION_EXPIRED",
                                    error_code=ErrorCode.DELEGATION_EXPIRED.value,
                                    message="run delegation credential expired during tool call",
                                )
                                return
                    self._heartbeat(session, run, state)
                    save_checkpoint(session, run_id=run.id, node="running", state=state)
                    append_event(
                        session,
                        run_id=run.id,
                        event_type="agent.step",
                        payload={
                            "step_no": step_index,
                            "step_count": state.get("step_count"),
                            "tool_call_count": state.get("tool_call_count"),
                            "parallel_read_count": len(prepared),
                        },
                    )
                    session.commit()
                    continue

                for tool_call in response.tool_calls:
                    tool_name = tool_call.name
                    args = dict(tool_call.arguments or {})
                    args_hash = canonical_args_hash(args)
                    signature = f"{tool_name}:{args_hash}"
                    if state.get("last_tool_signature") == signature:
                        repeat_count = int(state.get("repeat_count") or 0) + 1
                    else:
                        repeat_count = 1
                    state["last_tool_signature"] = signature
                    state["repeat_count"] = repeat_count
                    threshold = int(self.settings.agent_loop_detection_threshold)
                    if repeat_count >= threshold:
                        self._fail(
                            session, run, state,
                            terminal_reason="LOOP_DETECTED",
                            error_code=ErrorCode.INTERNAL_ERROR.value,
                            message="repeated identical tool call detected",
                            target_status="MANUAL",
                        )
                        aborted = True
                        break
                    tool_call_count = int(state.get("tool_call_count") or 0)
                    if tool_call_count >= int(self.settings.agent_max_tool_calls):
                        self._fail(
                            session, run, state,
                            terminal_reason="BUDGET_EXCEEDED",
                            error_code=ErrorCode.INTERNAL_ERROR.value,
                            message="run exceeded agent_max_tool_calls",
                        )
                        aborted = True
                        break
                    tool = self.registry.get(tool_name)
                    append_event(
                        session,
                        run_id=run.id,
                        event_type="tool.call",
                        payload={
                            "step_no": step_index,
                            "call_id": tool_call.call_id,
                            "tool_name": tool_name,
                            "args_hash": args_hash,
                            "access_type": tool.access_type if tool else None,
                        },
                    )
                    self._heartbeat(session, run, state)
                    result: ToolGatewayResult = await gateway.invoke(
                        run_id=run.id,
                        step_no=step_index,
                        call_id=tool_call.call_id,
                        tool_name=tool_name,
                        args=args,
                        delegated_token=delegated_token,
                        caller_roles=roles,
                        trace_id=run.trace_id,
                        agent_name=run.agent_name,
                        store_id=run.store_id,
                        user_id=run.user_id,
                        credential_expires_at=credential.token_expires_at,
                        allowed_tools=state.get("allowed_tools"),
                        call_store=SessionToolCallStore(session),
                    )
                    state["tool_call_count"] = tool_call_count + 1
                    append_event(
                        session,
                        run_id=run.id,
                        event_type="tool.result",
                        payload={
                            "step_no": step_index,
                            "call_id": tool_call.call_id,
                            "tool_name": tool_name,
                            "status": result.status,
                            "error_code": result.error_code,
                            "duration_ms": result.duration_ms,
                        },
                    )
                    if result.status == "WAITING_HUMAN":
                        approval_id = result.approval_id
                        if not approval_id:
                            self._fail(
                                session, run, state,
                                terminal_reason="TOOL_FAILED",
                                error_code=ErrorCode.TOOL_FAILED.value,
                                message="human-in-the-loop result missing approval id",
                            )
                            aborted = True
                            break
                        assert tool is not None
                        hitl_count = int(state.get("hitl_count") or 0) + 1
                        state["hitl_count"] = hitl_count
                        if hitl_count > int(self.settings.agent_max_hitl_requests):
                            self._fail(
                                session, run, state,
                                terminal_reason="MANUAL_TAKEOVER",
                                error_code=None,
                                message="run exceeded agent_max_hitl_requests",
                                target_status="MANUAL",
                            )
                            aborted = True
                            break
                        mode = tool.hitl_mode if tool.hitl_mode in {"APPROVAL", "CONFIRMATION"} else "APPROVAL"
                        target_status = "WAITING_APPROVAL" if mode == "APPROVAL" else "WAITING_CONFIRMATION"
                        now_wait = utc_now()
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
                                expires_at=now_wait
                                + timedelta(hours=int(self.settings.approval_expiry_hours)),
                                resolved_at=None,
                                created_at=now_wait,
                                updated_at=now_wait,
                            )
                            session.add(wait)
                            session.flush()
                        pending_approval = {
                            "tool_name": tool.name,
                            "call_id": tool_call.call_id,
                            "action_type": tool.action_type,
                            "approval_id": approval_id,
                            "wait_id": wait.id,
                            "approval_mode": mode,
                        }
                        state["pending_approval"] = pending_approval
                        state["waiting_tool_call"] = pending_approval
                        state["pending_wait"] = {"wait_id": wait.id, "wait_type": mode}
                        transition_run(
                            session,
                            run,
                            target_status,
                            payload={
                                "trigger": "hitl_required",
                                "tool_name": tool.name,
                                "call_id": tool_call.call_id,
                                "approval_id": approval_id,
                                "approval_mode": mode,
                                "action_type": tool.action_type,
                            },
                            node=target_status.lower(),
                            state=state,
                            approval_id=approval_id,
                            wait_id=wait.id,
                            event_type="hitl.required",
                            progress=max(run.progress, 50),
                            clear_lease=True,
                        )
                        session.commit()
                        return
                    if result.status == "OK":
                        model_data = redact_value(result.data)
                        messages_history.append(
                            {
                                "role": "tool",
                                "name": tool_name,
                                "tool_call_id": tool_call.call_id,
                                "content": json.dumps(
                                    {"status": "OK", "data": model_data},
                                    ensure_ascii=False,
                                    sort_keys=True,
                                ),
                            }
                        )
                        if tool is not None and tool.access_type == "write":
                            executed = state.get("executed_actions")
                            if not isinstance(executed, list):
                                executed = []
                            executed.append(
                                {
                                    "action_type": tool.action_type or tool.name,
                                    "tool_name": tool.name,
                                    "call_id": tool_call.call_id,
                                }
                            )
                            state["executed_actions"] = executed
                    else:
                        model_error = {
                            "status": result.status,
                            "error_code": result.error_code,
                            "message": result.message,
                        }
                        messages_history.append(
                            {
                                "role": "tool",
                                "name": tool_name,
                                "tool_call_id": tool_call.call_id,
                                "content": json.dumps(model_error, ensure_ascii=False, sort_keys=True),
                            }
                        )
                        if result.error_code == ErrorCode.DELEGATION_EXPIRED.value:
                            self._fail(
                                session, run, state,
                                terminal_reason="DELEGATION_EXPIRED",
                                error_code=ErrorCode.DELEGATION_EXPIRED.value,
                                message="run delegation credential expired during tool call",
                            )
                            aborted = True
                            break
                if aborted:
                    return
                self._heartbeat(session, run, state)
                save_checkpoint(session, run_id=run.id, node="running", state=state)
                append_event(
                    session,
                    run_id=run.id,
                    event_type="agent.step",
                    payload={
                        "step_no": step_index,
                        "step_count": state.get("step_count"),
                        "tool_call_count": state.get("tool_call_count"),
                    },
                )
                session.commit()
                continue

            # Final answer: deterministic verification with bounded VERIFYING -> RUNNING replan (A1).
            final_content = (response.content or "").strip()
            if final_content:
                messages_history.append({"role": "assistant", "content": final_content})
            has_content = bool(final_content)
            ungrounded_claim = _has_ungrounded_completion_claim(final_content, state)
            verification_passed = has_content and not ungrounded_claim
            failure_reason = (
                "model final response was empty"
                if not has_content
                else "model claimed completed write action without tool execution"
                if ungrounded_claim
                else None
            )
            verifications = state.get("verifications")
            if not isinstance(verifications, list):
                verifications = []
            verifications.append(
                {
                    "check_id": "final_response_present",
                    "passed": has_content,
                    "evidence": {"step_no": step_index, "has_content": has_content},
                }
            )
            if has_content:
                verifications.append(
                    {
                        "check_id": "no_ungrounded_completion_claim",
                        "passed": not ungrounded_claim,
                        "evidence": {"step_no": step_index, "ungrounded_claim": ungrounded_claim},
                    }
                )
            state["verifications"] = verifications
            state["result_summary"] = {
                "content": final_content,
                "steps": state.get("step_count"),
                "tool_calls": state.get("tool_call_count"),
                "status": "SUCCEEDED" if verification_passed else "VERIFYING",
                "model": run.model,
                "execution_mode": run.execution_mode,
                "routing_reason": state.get("execution_routing_reason") or state.get("routing_reason"),
                "confidence": state.get("routing_confidence", state.get("confidence")),
                "domains": state.get("routing_domains", state.get("domains")),
            }
            state.update(self._lease_state())
            transition_run(
                session,
                run,
                "VERIFYING",
                payload={"trigger": "final_response_verification"},
                node="verifying",
                state=state,
                progress=max(run.progress, 90),
                clear_lease=False,
            )
            if verification_passed:
                transition_run(
                    session,
                    run,
                    "SUCCEEDED",
                    payload={"trigger": "verification_passed"},
                    node="completed",
                    state=state,
                    terminal_reason="TASK_COMPLETED",
                    progress=100,
                    clear_lease=True,
                )
                session.commit()
                return

            replan_count = int(state.get("replan_count") or 0)
            max_replans = max(0, int(getattr(self.settings, "agent_max_replans", 2)))
            if replan_count < max_replans:
                state["replan_count"] = replan_count + 1
                feedback = (
                    "最终回答为空，请基于已有工具证据给出简洁中文结论；若缺少信息请先调用只读工具查询。"
                    if not has_content
                    else "你的回答声称写操作已完成，但当前运行尚未执行任何写工具或审批。请修正表述，说明仅提供建议或需先调用相应提案工具等待人工审批。"
                )
                messages_history.append({"role": "user", "content": feedback})
                state.update(self._lease_state())
                transition_run(
                    session,
                    run,
                    "RUNNING",
                    payload={
                        "trigger": "verification_replan",
                        "replan_count": state["replan_count"],
                        "reason": failure_reason,
                    },
                    node="replan",
                    state=state,
                    progress=max(run.progress, 60),
                    clear_lease=False,
                )
                session.commit()
                continue

            state["result_summary"]["status"] = "MANUAL"
            transition_run(
                session,
                run,
                "MANUAL",
                payload={
                    "trigger": "replan_exhausted",
                    "replan_count": replan_count,
                    "reason": failure_reason,
                },
                node="manual",
                state=state,
                terminal_reason="REPLAN_EXHAUSTED",
                error_code=ErrorCode.INTERNAL_ERROR.value,
                error_message=failure_reason or "verification failed after replanning",
                progress=run.progress,
                clear_lease=True,
            )
            session.commit()
            return
