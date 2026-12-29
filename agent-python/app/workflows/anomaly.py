"""Order anomaly workflow (T24): context/SOP citations, verified close, confirmations and approval proposals."""
from __future__ import annotations

import json
import re
from typing import Any

from sqlalchemy.orm import Session

from app.core.errors import ErrorCode
from app.models.entities import AgentRun
from app.workflows.domain_base import (
    BusinessWorkflow,
    WorkflowAborted,
    collect_uuid_values,
    extract_float,
    extract_int,
    extract_iso_datetime,
    extract_json_payload,
    extract_labeled_text,
    extract_labeled_uuid,
    extract_list,
    first_uuid_text,
    is_uuid_text,
    kv_text,
    pick,
    recursive_get,
)

_VERIFIED_STATUSES = {"VERIFIED", "RESOLVED", "PASSED", "SUCCESS", "CLOSED", "COMPLETED"}


def _find_order_items(source: Any, depth: int = 4) -> list[dict[str, Any]]:
    if depth < 0 or source is None:
        return []
    if isinstance(source, list):
        for item in source[:10]:
            found = _find_order_items(item, depth - 1)
            if found:
                return found
        return []
    if not isinstance(source, dict):
        return []
    for key in ("order_items", "orderItems"):
        value = source.get(key)
        if isinstance(value, list) and value and all(isinstance(item, dict) for item in value):
            return [dict(item) for item in value]
    if isinstance(source.get("order"), dict):
        found = _find_order_items(source["order"], depth - 1)
        if found:
            return found
    for key in ("order_detail", "orderDetail", "data", "context"):
        if isinstance(source.get(key), dict):
            found = _find_order_items(source[key], depth - 1)
            if found:
                return found
    items = source.get("items")
    if isinstance(items, list) and items and all(isinstance(item, dict) for item in items):
        if any(
            any(key in item for key in ("order_item_id", "item_id", "sku_id", "product_id"))
            for item in items
        ):
            return [dict(item) for item in items]
    return []


class AnomalyWorkflow(BusinessWorkflow):
    workflow_name = "anomaly_ops"
    skill_id = "anomaly_ops"
    state_key = "anomaly_workflow"
    domain = "ANOMALY"

    # ------------------------------------------------------------ parsing
    def _ids(self, goal: str, payload: dict[str, Any], state: dict[str, Any]) -> dict[str, str | None]:
        entities = state.get("entities") or {}
        anomaly_id = (
            str(payload.get("anomaly_id") or "")
            or str(entities.get("anomaly_id") or "")
            or extract_labeled_uuid(goal, (r"异常\s*(?:工单)?\s*(?:ID|id|编号)?", r"anomaly[_\s-]?id"))
        )
        order_id = (
            str(payload.get("order_id") or "")
            or str(entities.get("order_id") or "")
            or extract_labeled_uuid(goal, (r"订单\s*(?:ID|id|编号)?", r"order[_\s-]?id"))
        )
        sku_id = (
            str(payload.get("sku_id") or "")
            or str(entities.get("sku_id") or "")
            or extract_labeled_uuid(goal, (r"sku\s*(?:ID|id|编号)?", r"规格\s*(?:ID|id|编号)?"))
        )
        if not anomaly_id:
            assigned = {
                str(value).lower()
                for key, value in entities.items()
                if key != "uuids" and isinstance(value, str) and is_uuid_text(value)
            }
            blocked = assigned | collect_uuid_values(payload, exclude_keys=("anomaly_id",))
            uuids = [
                str(value).lower()
                for value in (entities.get("uuids") or [])
                if is_uuid_text(value) and str(value).lower() not in blocked
            ]
            if len(uuids) == 1 and any(word in goal for word in ("异常", "anomaly")) and not order_id and not sku_id:
                anomaly_id = uuids[0]
        return {"anomaly_id": anomaly_id, "order_id": order_id, "sku_id": sku_id}

    @staticmethod
    def _context_issue(context: dict[str, Any]) -> tuple[str, str] | None:
        confidence = recursive_get(context, ("confidence", "confidence_score", "confidenceScore"))
        if confidence is not None:
            try:
                if float(confidence) < 0.6:
                    return (
                        "LOW_CONFIDENCE",
                        f"异常上下文置信度较低（{confidence}），未执行任何写操作或关闭，已转人工复核。",
                    )
            except (TypeError, ValueError):
                pass
        conflict = recursive_get(
            context, ("conflict", "evidence_conflict", "has_conflict", "hasConflict", "conflicts")
        )
        if (
            conflict is True
            or (isinstance(conflict, list) and len(conflict) > 0)
            or (isinstance(conflict, dict) and bool(conflict))
            or (isinstance(conflict, str) and conflict.strip().lower() in {"true", "1", "yes", "conflict"})
        ):
            return (
                "EVIDENCE_CONFLICT",
                "异常上下文证据存在冲突，无法确认处理结论，未执行任何写操作或关闭，已转人工复核。",
            )
        manual = recursive_get(
            context,
            ("needs_manual", "manual_required", "requires_manual", "needs_human", "handoff_to_human", "handoff"),
        )
        if manual is True:
            return ("MANUAL_REQUIRED", "异常上下文要求人工处理，已转人工，未执行任何写操作或关闭。")
        status = str(recursive_get(context, ("status", "anomaly_status", "state"), default="") or "").upper()
        if status in {"MANUAL", "REPLAN"}:
            return ("MANUAL_REQUIRED", f"异常工单当前状态为 {status}，需人工处理，未自动执行写操作。")
        return None

    async def _resolve_order_id(
        self, context: dict[str, Any] | None, state: dict[str, Any], goal: str, payload: dict[str, Any]
    ) -> str:
        candidate = (
            str(payload.get("order_id") or "")
            or str((state.get("entities") or {}).get("order_id") or "")
            or extract_labeled_uuid(goal, (r"订单\s*(?:ID|id|编号)?", r"order[_\s-]?id"))
        )
        if not candidate and isinstance(context, dict):
            candidate = str(recursive_get(context, ("order_id",), default="") or "")
        if candidate and is_uuid_text(candidate):
            return candidate
        match = re.search(r"订单[^\n]{0,8}([0-9a-fA-F-]{36})", goal)
        return match.group(1).lower() if match else ""

    @staticmethod
    def _action_text(goal: str) -> str:
        text = re.sub(
            r"(?:通知内容|消息内容|内容|content|原因|reason)\s*(?:为|是|[:：=])?\s*[^\n，,;；。]*",
            "",
            str(goal or ""),
            flags=re.I,
        )
        return text

    # ------------------------------------------------------------- execute
    async def execute_new(self, session: Session, run: AgentRun, state: dict[str, Any]) -> None:
        goal = run.goal or ""
        lowered = goal.lower()
        action_text = self._action_text(goal)
        action_lowered = action_text.lower()
        payload = extract_json_payload(goal) or {}
        ids = self._ids(goal, payload, state)
        anomaly_id = ids.get("anomaly_id") or ""
        order_id = ids.get("order_id") or ""
        sku_id = ids.get("sku_id") or ""
        wf = state.setdefault(self.state_key, {})
        if not state.get("allowed_tools"):
            await self._finish_manual(
                session,
                run,
                state,
                outcome="PERMISSION_DENIED",
                message="当前角色没有异常运营 Skill 权限，未执行任何读写操作。",
                error_code=ErrorCode.FORBIDDEN.value,
            )
            return
        if any(word in lowered for word in ("扫描", "scan_order_anomalies")) and "扫描" in goal or "scan_order_anomalies" in lowered:
            await self._scan(session, run, state, goal, payload)
            return
        if (
            any(word in lowered for word in ("异常工单列表", "list_anomaly_tickets", "异常列表"))
            or ("异常工单" in goal and any(word in goal for word in ("查询", "查看", "列表")) and not anomaly_id and not order_id)
        ):
            await self._list_tickets(session, run, state, goal, payload)
            return
        action_verbs = (
            "补发", "重发", "reship", "退款", "refund", "补偿", "赔付", "采购", "补货",
            "库存调整", "调整库存", "加急", "催仓", "催发货", "联系客户", "通知客户",
            "风险标记", "标记风险", "关闭异常", "关闭工单", "保存方案", "处理方案",
            "验证异常", "核验异常", "close_anomaly", "save_anomaly_plan",
        )
        rag_policy_question = any(
            word in lowered for word in ("sop", "政策", "规则", "规范", "操作指引", "赔付标准", "制度")
        ) or ("流程" in goal and not any(word in lowered for word in action_verbs))
        actionable = any(word in lowered for word in action_verbs)
        if rag_policy_question and not anomaly_id and not order_id and not actionable:
            await self._knowledge_query(session, run, state, goal, payload)
            return

        context: dict[str, Any] | None = None
        if anomaly_id:
            if not is_uuid_text(anomaly_id):
                await self._finish_clarification(session, run, state, "异常工单 ID 格式不正确，请提供有效 UUID。")
                return
            context_result = await self._invoke_tool(
                session, run, state,
                logical_id=f"get_anomaly_context:{anomaly_id}",
                tool_name="get_anomaly_context",
                args={"anomaly_id": anomaly_id},
            )
            if context_result.status != "OK" or not isinstance(context_result.data, dict):
                await self._finish_tool_failure(session, run, state, result=context_result, what="异常工单上下文")
                return
            context = context_result.data
            wf["anomaly_id"] = anomaly_id
            wf["context"] = context
            state["anomaly_context"] = context
            issue = self._context_issue(context)
            if issue is not None:
                outcome, message = issue
                self._record_verification(
                    state, f"{self.workflow_name}_context_check", False,
                    {"anomaly_id": anomaly_id, "issue": outcome, "confidence": recursive_get(context, ("confidence", "confidence_score"))},
                )
                await self._finish_manual(
                    session, run, state, outcome=outcome, message=message,
                    error_code=None, transfer_reason=f"anomaly_{outcome.lower()}",
                )
                return

        # RAG citations only when policy/SOP/rule questions are involved.
        if rag_policy_question:
            await self._apply_anomaly_rag(session, run, state, goal, context)
            if run.status in {"SUCCEEDED", "MANUAL", "FAILED", "CANCELLED"}:
                return

        wants_reship = any(word in action_lowered for word in ("补发", "重发", "reship"))
        wants_refund = any(word in action_lowered for word in ("退款", "refund")) and not any(
            word in action_text for word in ("退款政策", "退款规则")
        )
        wants_compensation = any(word in action_lowered for word in ("补偿", "赔付")) and not any(
            word in action_text for word in ("政策", "规则", "标准", "依据")
        )
        wants_purchase = any(word in action_lowered for word in ("采购", "补货")) and any(
            word in action_lowered for word in ("数量", "quantity", "供应商", "supplier", "采购单")
        )
        wants_adjustment = any(word in action_lowered for word in ("库存调整", "调整库存", "adjust_inventory")) or (
            "调整" in action_text and "库存" in action_text
        )
        wants_expedite = any(word in action_lowered for word in ("加急", "催仓", "催发货", "expedite_warehouse"))
        wants_contact = any(word in action_lowered for word in ("联系客户", "通知客户", "contact_customer"))
        wants_risk = any(word in action_lowered for word in ("风险标记", "标记风险", "mark_order_risk")) or (
            "标记" in action_text and "风险" in action_text
        )
        wants_close = any(word in action_lowered for word in ("关闭异常", "关闭工单", "close_anomaly")) or (
            "关闭" in action_text and "异常" in action_text
        )
        wants_verify = any(word in action_lowered for word in ("验证异常", "核验异常", "verify_anomaly_result"))
        wants_plan = any(word in action_lowered for word in ("保存方案", "处理方案", "save_anomaly_plan")) or (
            any(word in action_text for word in ("保存", "生成", "创建", "记录")) and "方案" in action_text
        )

        effective_order_id = await self._resolve_order_id(context, state, goal, payload) or order_id
        if effective_order_id:
            order_id = effective_order_id

        if wants_close and not any(
            (wants_reship, wants_refund, wants_compensation, wants_purchase, wants_adjustment,
             wants_expedite, wants_contact, wants_risk, wants_verify, wants_plan)
        ):
            await self._close_anomaly(session, run, state, goal, payload, anomaly_id, context)
            return
        if wants_plan and not any(
            (wants_reship, wants_refund, wants_compensation, wants_purchase, wants_adjustment,
             wants_expedite, wants_contact, wants_risk)
        ):
            await self._save_plan(session, run, state, goal, payload, anomaly_id, context)
            return
        if wants_verify and not any(
            (wants_reship, wants_refund, wants_compensation, wants_purchase, wants_adjustment,
             wants_expedite, wants_contact, wants_risk)
        ):
            await self._verify_only(session, run, state, anomaly_id, context)
            return
        if wants_reship or wants_refund or wants_compensation or wants_purchase or wants_adjustment or wants_expedite or wants_contact or wants_risk:
            if "关闭" in action_text and anomaly_id:
                wf["close_after_action"] = True
            if wants_reship:
                await self._propose_reship(session, run, state, goal, payload, anomaly_id, order_id, context)
                return
            if wants_refund:
                await self._propose_refund(session, run, state, goal, payload, anomaly_id, order_id, context)
                return
            if wants_compensation:
                await self._propose_compensation(session, run, state, goal, payload, anomaly_id, order_id, context)
                return
            if wants_purchase:
                await self._propose_purchase(session, run, state, goal, payload, anomaly_id, sku_id, context)
                return
            if wants_adjustment:
                await self._propose_adjustment(session, run, state, goal, payload, anomaly_id, sku_id, context)
                return
            if wants_expedite:
                await self._expedite(session, run, state, goal, payload, anomaly_id, order_id, context)
                return
            if wants_contact:
                await self._contact(session, run, state, goal, payload, anomaly_id, order_id, context)
                return
            if wants_risk:
                await self._mark_risk(session, run, state, goal, payload, order_id, context)
                return
        if anomaly_id or order_id:
            await self._analyze(session, run, state, anomaly_id, order_id, context)
            return
        if rag_policy_question:
            await self._knowledge_query(session, run, state, goal, payload)
            return
        await self._finish_clarification(
            session,
            run,
            state,
            "请提供异常工单 ID/订单 ID 或明确异常动作（扫描、列表、分析、保存方案、补发、退款、采购、库存调整、加急、联系客户、标记风险、关闭异常）。",
        )

    # ----------------------------------------------------------- RAG helpers
    def _rag_tool(self, goal: str, context: dict[str, Any] | None) -> tuple[str, str]:
        lowered = goal.lower()
        context_tool = str(
            recursive_get(context or {}, ("rag_tool", "knowledge_tool"), default="") or ""
        ).lower()
        if "search_policy" in context_tool or "policy" in context_tool:
            return "search_policy", "POLICY"
        if "search_sop" in context_tool or "sop" in context_tool:
            return "search_sop", "SOP"
        if any(word in goal for word in ("SOP", "sop", "流程", "规范", "操作指引")):
            return "search_sop", "SOP"
        if any(word in lowered for word in ("policy", "政策", "规则", "制度", "赔付标准")):
            return "search_policy", "POLICY"
        context_query = recursive_get(context or {}, ("policy_query", "sop_query"), default=None)
        if isinstance(context_query, str) and "sop" in context_query.lower():
            return "search_sop", "SOP"
        return "search_sop", "SOP"

    async def _apply_anomaly_rag(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, context: dict[str, Any] | None
    ) -> None:
        tool_name, _doctype = self._rag_tool(goal, context)
        query = str(
            recursive_get(context or {}, ("policy_query", "sop_query", "knowledge_query"), default="")
            or goal
        ).strip()
        result, items, no_answer, conflict = await self._retrieve_knowledge(
            session,
            run,
            state,
            logical_prefix=f"anomaly_rag:{tool_name}",
            tool_name=tool_name,
            query=query[:500],
        )
        if result.status != "OK":
            await self._finish_tool_failure(session, run, state, result=result, what="SOP/政策知识库")
            return
        if conflict:
            await self._finish_manual(
                session, run, state,
                outcome="RAG_CONFLICT",
                message="检索到的 SOP/政策依据存在冲突，未得出确定性结论，已转人工核实，未执行任何写操作。",
                error_code=None,
                transfer_reason="anomaly_rag_conflict",
            )
            return
        if no_answer:
            await self._finish_manual(
                session, run, state,
                outcome="RAG_NO_ANSWER",
                message="未检索到可靠的 SOP/政策依据，无法给出确定性结论，已转人工处理，未执行任何写操作。",
                error_code=ErrorCode.RAG_NO_ANSWER.value,
                transfer_reason="anomaly_rag_no_answer",
            )

    async def _knowledge_query(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any]
    ) -> None:
        tool_name, _doctype = self._rag_tool(goal, None)
        result, items, no_answer, conflict = await self._retrieve_knowledge(
            session,
            run,
            state,
            logical_prefix=f"anomaly_knowledge:{tool_name}",
            tool_name=tool_name,
            query=goal[:500],
        )
        if result.status != "OK":
            await self._finish_tool_failure(session, run, state, result=result, what="SOP/政策知识库")
            return
        if conflict:
            await self._finish_manual(
                session, run, state,
                outcome="RAG_CONFLICT",
                message="检索到的 SOP/政策依据存在冲突，未得出确定性结论，已转人工核实。",
                error_code=None, transfer_reason="anomaly_rag_conflict",
            )
            return
        if no_answer:
            await self._finish_manual(
                session, run, state,
                outcome="RAG_NO_ANSWER",
                message="未检索到可靠的 SOP/政策依据，无法给出确定性答复，已转人工处理。",
                error_code=ErrorCode.RAG_NO_ANSWER.value,
                transfer_reason="anomaly_rag_no_answer",
            )
            return
        lines = []
        for index, item in enumerate(items[:5], start=1):
            title = item.get("title") or item.get("document_id") or "知识文档"
            snippet = str(item.get("content") or item.get("snippet") or "")[:300]
            lines.append(f"[{index}] {title}：{snippet}")
        content = "SOP/政策检索结果：\n" + "\n".join(lines) + self._citation_footer(items)
        analysis = await self._model_analyze(
            session, run, state, purpose="anomaly_knowledge", facts={"query": goal[:500], "items": items[:5]}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome="ANOMALY_KNOWLEDGE", content=content, action=tool_name, citations=items
        )

    # ------------------------------------------------------------- read paths
    async def _scan(self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any]) -> None:
        args: dict[str, Any] = {}
        scope = payload.get("scope") or extract_labeled_text(goal, (r"范围", r"scope"))
        if isinstance(scope, str) and scope:
            args["scope"] = scope
        result = await self._invoke_tool(
            session, run, state, logical_id="scan_order_anomalies", tool_name="scan_order_anomalies", args=args
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="异常扫描结果")
            return
        data = result.data
        items = extract_list(data, ("anomalies", "items", "tickets", "records", "findings"))
        if not items:
            content = "异常扫描已完成，未发现新的异常工单（或接口未返回异常项）。"
            outcome = "ANOMALY_SCAN_EMPTY"
        else:
            lines = []
            for item in items[:10]:
                if isinstance(item, dict):
                    lines.append(
                        kv_text(
                            [
                                ("异常工单", pick(item, "anomaly_id", "id")),
                                ("类型", pick(item, "anomaly_type", "type")),
                                ("订单", pick(item, "order_id")),
                                ("状态", pick(item, "status")),
                            ]
                        )
                    )
            content = f"异常扫描发现 {len(items)} 条异常。\n" + "\n".join(lines)
            outcome = "ANOMALY_SCAN"
        analysis = await self._model_analyze(
            session, run, state, purpose="anomaly_scan", facts={"items": items[:10], "count": len(items)}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action="scan_order_anomalies"
        )

    async def _list_tickets(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any]
    ) -> None:
        args: dict[str, Any] = {}
        for key in ("status", "anomaly_type", "page", "page_size"):
            if payload.get(key) is not None:
                args[key] = payload[key]
        if "status" not in args:
            value = extract_labeled_text(goal, (r"状态", r"status"))
            if value and value.upper() in {
                "OPEN", "ANALYZING", "PENDING_APPROVAL", "PENDING_CONFIRMATION", "EXECUTING",
                "VERIFYING", "CLOSED", "REJECTED", "FAILED", "REPLAN", "MANUAL",
            }:
                args["status"] = value.upper()
        result = await self._invoke_tool(
            session, run, state, logical_id="list_anomaly_tickets", tool_name="list_anomaly_tickets", args=args
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="异常工单列表")
            return
        items = extract_list(result.data, ("tickets", "anomalies", "items", "list", "records"))
        if not items:
            content = "未查询到异常工单记录。"
            outcome = "INSUFFICIENT_DATA"
        else:
            lines = []
            for item in items[:10]:
                if isinstance(item, dict):
                    lines.append(
                        kv_text(
                            [
                                ("异常工单", pick(item, "anomaly_id", "id")),
                                ("类型", pick(item, "anomaly_type", "type")),
                                ("订单", pick(item, "order_id")),
                                ("状态", pick(item, "status")),
                            ]
                        )
                    )
            content = f"异常工单共 {len(items)} 条。\n" + "\n".join(lines)
            outcome = "ANOMALY_TICKET_LIST"
        analysis = await self._model_analyze(
            session, run, state, purpose="anomaly_list", facts={"items": items[:10], "count": len(items)}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action="list_anomaly_tickets"
        )

    async def _analyze(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        anomaly_id: str,
        order_id: str,
        context: dict[str, Any] | None,
    ) -> None:
        facts = {"context": context or {}, "order_id": order_id, "anomaly_id": anomaly_id}
        analysis = await self._model_analyze(
            session, run, state, purpose="anomaly_analysis", facts=facts
        )
        await self._apply_model_handoff(session, run, state, analysis)
        data = context or {}
        summary = kv_text(
            [
                ("异常工单", anomaly_id or None),
                ("订单", order_id or None),
                ("异常类型", recursive_get(data, ("anomaly_type", "type"))),
                ("状态", recursive_get(data, ("status", "anomaly_status"))),
                ("置信度", recursive_get(data, ("confidence", "confidence_score"))),
                ("风险等级", recursive_get(data, ("risk_level", "severity"))),
                ("证据", recursive_get(data, ("evidence", "summary", "reason", "description"))),
            ]
        )
        citations = state.get("citations") or []
        content = "异常上下文分析：" + (summary or "未返回可展示字段。") + self._citation_footer(citations)
        await self._finish_success(
            session, run, state, outcome="ANOMALY_ANALYSIS", content=content, action="get_anomaly_context", citations=citations
        )

    async def _verify_only(
        self, session: Session, run: AgentRun, state: dict[str, Any], anomaly_id: str, context: dict[str, Any] | None
    ) -> None:
        if not anomaly_id or not is_uuid_text(anomaly_id):
            await self._finish_clarification(session, run, state, "验证异常结果需要 anomaly_id（UUID）。")
            return
        result = await self._invoke_tool(
            session, run, state,
            logical_id=f"verify_anomaly:{anomaly_id}",
            tool_name="verify_anomaly_result",
            args={"anomaly_id": anomaly_id},
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="异常验证结果")
            return
        verified, status, evidence = self._parse_verified(result.data)
        facts = {"anomaly_id": anomaly_id, "data": result.data, "context": context or {}}
        analysis = await self._model_analyze(
            session, run, state, purpose="anomaly_verify", facts=facts
        )
        await self._apply_model_handoff(session, run, state, analysis)
        verification = {"verified": verified, "status": status, "anomaly_id": anomaly_id, "evidence": evidence}
        self._record_verification(state, f"{self.workflow_name}_verify", verified, verification)
        content = (
            "异常结果已验证通过。"
            if verified
            else "异常验证接口尚未返回通过结果，未关闭异常，请以验证结果为准。"
        ) + self._citation_footer(state.get("citations") or [])
        await self._finish_success(
            session, run, state,
            outcome="ANOMALY_VERIFIED" if verified else "ANOMALY_UNVERIFIED",
            content=content,
            action="verify_anomaly_result",
            verification=verification,
            citations=state.get("citations") or [],
        )

    # --------------------------------------------------------- plan/close
    def _build_plan(self, goal: str, payload: dict[str, Any], anomaly_id: str, context: dict[str, Any] | None) -> dict[str, Any]:
        plan = payload.get("plan_json")
        if isinstance(plan, dict) and isinstance(plan.get("steps"), list):
            return {"steps": plan["steps"]}
        if isinstance(payload.get("steps"), list):
            return {"steps": payload["steps"]}
        anomaly_type = str(
            recursive_get(context or {}, ("anomaly_type", "type"), default="") or ""
        ).upper()
        mapping = {
            "LATE_SHIPMENT": ["EXPEDITE_WAREHOUSE", "CONTACT_CUSTOMER"],
            "LOGISTICS_STALLED": ["EXPEDITE_WAREHOUSE", "CONTACT_CUSTOMER"],
            "REFUND_SURGE": ["VERIFY_ANOMALY_RESULT", "PROPOSE_REFUND"],
            "AMOUNT_MISMATCH": ["VERIFY_ANOMALY_RESULT"],
            "STATE_INCONSISTENCY": ["VERIFY_ANOMALY_RESULT"],
            "PAYMENT_EXCEPTION": ["VERIFY_ANOMALY_RESULT"],
        }
        action_types = mapping.get(anomaly_type, ["VERIFY_ANOMALY_RESULT"])
        goal_hint = "需按流程人工确认或审批后执行"
        steps = [
            {
                "action_type": action_type,
                "params": {},
                "reason": f"基于异常上下文生成的步骤（{anomaly_type or 'GENERAL'}）；{goal_hint}。",
            }
            for action_type in action_types
        ]
        return {"steps": steps}

    async def _save_plan(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        goal: str,
        payload: dict[str, Any],
        anomaly_id: str,
        context: dict[str, Any] | None,
    ) -> None:
        if not anomaly_id or not is_uuid_text(anomaly_id):
            await self._finish_clarification(session, run, state, "保存异常处理方案需要 anomaly_id（UUID）。")
            return
        plan_json = self._build_plan(goal, payload, anomaly_id, context)
        args = {"anomaly_id": anomaly_id, "plan_json": plan_json}
        analysis = await self._model_analyze(
            session, run, state, purpose="anomaly_save_plan", facts={"args": args, "context": context or {}}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"save_anomaly_plan:{anomaly_id}:{json.dumps(plan_json, sort_keys=True, ensure_ascii=False)[:60]}",
            tool_name="save_anomaly_plan",
            args=args,
            stage="ANOMALY_PLAN_SAVED",
        )
        content = "已保存异常处理方案（未关闭异常，未自动执行高风险动作；后续动作需人工确认或审批）。" + self._citation_footer(
            state.get("citations") or []
        )
        await self._finish_success(
            session, run, state,
            outcome="ANOMALY_PLAN_SAVED",
            content=content,
            action="save_anomaly_plan",
            verification={"verified": True, "plan_steps": len(plan_json.get("steps") or []), "result": result.data},
            citations=state.get("citations") or [],
        )

    async def _close_anomaly(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        goal: str,
        payload: dict[str, Any],
        anomaly_id: str,
        context: dict[str, Any] | None,
    ) -> None:
        if not anomaly_id or not is_uuid_text(anomaly_id):
            await self._finish_clarification(session, run, state, "关闭异常工单需要 anomaly_id（UUID）。")
            return
        verify_result = await self._invoke_tool(
            session, run, state,
            logical_id=f"verify_before_close:{anomaly_id}",
            tool_name="verify_anomaly_result",
            args={"anomaly_id": anomaly_id},
        )
        if verify_result.status != "OK" or not isinstance(verify_result.data, dict):
            await self._finish_tool_failure(session, run, state, result=verify_result, what="异常验证结果")
            return
        verified, status, evidence = self._parse_verified(verify_result.data)
        if not verified:
            self._record_verification(
                state, f"{self.workflow_name}_close_blocked", False,
                {"anomaly_id": anomaly_id, "status": status, "evidence": evidence},
            )
            await self._finish_manual(
                session,
                run,
                state,
                outcome="CLOSE_BLOCKED_UNVERIFIED",
                message=f"异常结果尚未通过验证（状态：{status or '未知'}），未关闭异常工单，请人工复核。",
                error_code=None,
                transfer_reason="close_requires_verification",
            )
            return
        reason = extract_labeled_text(goal, (r"关闭原因", r"原因", r"reason")) or "异常处理结果已验证通过，关闭异常工单"
        args = {"anomaly_id": anomaly_id, "reason": str(reason)}
        analysis = await self._model_analyze(
            session, run, state, purpose="anomaly_close",
            facts={"args": args, "context": context or {}, "verification": {"verified": True, "status": status, "evidence": evidence}},
        )
        await self._apply_model_handoff(session, run, state, analysis)
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"close_anomaly:{anomaly_id}",
            tool_name="close_anomaly",
            args=args,
            stage="ANOMALY_CLOSED",
        )
        verification = {"verified": True, "status": status, "anomaly_id": anomaly_id, "evidence": evidence}
        self._record_verification(state, f"{self.workflow_name}_close", True, verification)
        content = "异常验证已通过，异常工单已关闭。" + self._citation_footer(state.get("citations") or [])
        await self._finish_success(
            session, run, state,
            outcome="ANOMALY_CLOSED",
            content=content,
            action="close_anomaly",
            verification={**verification, "close_result": result.data},
            citations=state.get("citations") or [],
        )

    # ------------------------------------------------------------- actions
    async def _write_action(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        *,
        tool_name: str,
        args: dict[str, Any],
        logical_id: str,
        stage: str,
        action_type: str,
        verify: dict[str, Any],
        context: dict[str, Any] | None,
    ) -> None:
        analysis = await self._model_analyze(
            session, run, state, purpose=f"anomaly_{action_type.lower()}",
            facts={"action": action_type, "args": args, "context": context or {}},
        )
        await self._apply_model_handoff(session, run, state, analysis)
        result = await self._invoke_write(
            session, run, state,
            logical_id=logical_id,
            tool_name=tool_name,
            args=args,
            stage=stage,
            verify=verify,
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": action_type, "args": args, "verify": verify},
            None,
            result.data,
        )

    async def _expedite(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any],
        anomaly_id: str, order_id: str, context: dict[str, Any] | None,
    ) -> None:
        if not order_id or not is_uuid_text(order_id):
            await self._finish_clarification(session, run, state, "加急仓库需要提供订单 ID（order_id，UUID）。")
            return
        reason = extract_labeled_text(goal, (r"原因", r"reason")) or "异常订单加急处理"
        args: dict[str, Any] = {"order_id": order_id, "reason": str(reason)}
        if anomaly_id and is_uuid_text(anomaly_id):
            args["anomaly_id"] = anomaly_id
        verify = {"action_kind": "confirm", "action_type": "EXPEDITE_WAREHOUSE", "anomaly_id": anomaly_id or None, "order_id": order_id}
        await self._write_action(
            session, run, state,
            tool_name="expedite_warehouse", args=args,
            logical_id=f"expedite:{order_id}:{anomaly_id or '-'}",
            stage="WAITING_EXPEDITE_CONFIRMATION",
            action_type="EXPEDITE_WAREHOUSE", verify=verify, context=context,
        )

    async def _contact(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any],
        anomaly_id: str, order_id: str, context: dict[str, Any] | None,
    ) -> None:
        if not order_id or not is_uuid_text(order_id):
            await self._finish_clarification(session, run, state, "联系客户需要提供订单 ID（order_id，UUID）。")
            return
        content = extract_labeled_text(goal, (r"通知内容", r"消息内容", r"内容", r"content")) or (
            "您好，您的订单出现异常，我们已记录并正在加急核实处理，请留意后续通知。"
        )
        args: dict[str, Any] = {"order_id": order_id, "content": str(content)}
        if anomaly_id and is_uuid_text(anomaly_id):
            args["anomaly_id"] = anomaly_id
        verify = {"action_kind": "confirm", "action_type": "CONTACT_CUSTOMER", "anomaly_id": anomaly_id or None, "order_id": order_id}
        await self._write_action(
            session, run, state,
            tool_name="contact_customer", args=args,
            logical_id=f"contact:{order_id}:{anomaly_id or '-'}:{len(str(content))}",
            stage="WAITING_CONTACT_CONFIRMATION",
            action_type="CONTACT_CUSTOMER", verify=verify, context=context,
        )

    async def _mark_risk(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any],
        order_id: str, context: dict[str, Any] | None,
    ) -> None:
        if not order_id or not is_uuid_text(order_id):
            await self._finish_clarification(session, run, state, "标记订单风险需要提供订单 ID（order_id，UUID）。")
            return
        risk_level = str(payload.get("risk_level") or "").upper()
        if risk_level not in {"LOW", "MEDIUM", "HIGH"}:
            match = re.search(r"(高风险|中风险|低风险|HIGH|MEDIUM|LOW)", goal, re.I)
            if match:
                token = match.group(1).upper()
                risk_level = {"高风险": "HIGH", "中风险": "MEDIUM", "低风险": "LOW"}.get(token, token)
            else:
                risk_level = "MEDIUM"
        reason = extract_labeled_text(goal, (r"原因", r"reason")) or "异常工单风险标记"
        args = {"order_id": order_id, "risk_level": risk_level, "reason": str(reason)}
        verify = {"action_kind": "confirm", "action_type": "MARK_ORDER_RISK", "anomaly_id": None, "order_id": order_id}
        await self._write_action(
            session, run, state,
            tool_name="mark_order_risk", args=args,
            logical_id=f"mark_risk:{order_id}:{risk_level}",
            stage="WAITING_RISK_CONFIRMATION",
            action_type="MARK_ORDER_RISK", verify=verify, context=context,
        )

    async def _order_items_for_action(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        goal: str,
        payload: dict[str, Any],
        order_id: str,
        context: dict[str, Any] | None,
    ) -> list[dict[str, Any]]:
        raw_payload_items = payload.get("items")
        items: list[dict[str, Any]] = []
        if isinstance(raw_payload_items, list) and raw_payload_items and all(isinstance(item, dict) for item in raw_payload_items):
            items = [dict(item) for item in raw_payload_items]
        if not items and isinstance(context, dict):
            items = _find_order_items(context)
        if not items and order_id and is_uuid_text(order_id):
            order_result = await self._invoke_tool(
                session, run, state,
                logical_id=f"get_order_for_anomaly:{order_id}",
                tool_name="get_order_detail",
                args={"order_id": order_id},
            )
            if order_result.status == "OK" and isinstance(order_result.data, dict):
                items = _find_order_items(order_result.data)
                state.setdefault(self.state_key, {})["order_items"] = items
            elif order_result.status != "OK":
                await self._finish_tool_failure(session, run, state, result=order_result, what="订单明细")
                raise WorkflowAborted()
        return items

    async def _propose_reship(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any],
        anomaly_id: str, order_id: str, context: dict[str, Any] | None,
    ) -> None:
        if not order_id or not is_uuid_text(order_id):
            await self._finish_clarification(session, run, state, "补发提案需要提供订单 ID（order_id，UUID）。")
            return
        raw_items = await self._order_items_for_action(session, run, state, goal, payload, order_id, context)
        items: list[dict[str, Any]] = []
        for raw in raw_items:
            item_id = str(pick(raw, "order_item_id", "item_id", "id", default="") or "")
            if is_uuid_text(item_id):
                quantity = pick(raw, "quantity", "qty", default=1)
                try:
                    qty = max(1, int(quantity))
                except (TypeError, ValueError):
                    qty = 1
                items.append({"order_item_id": item_id, "quantity": qty})
        if not items:
            await self._finish_manual(
                session, run, state,
                outcome="INSUFFICIENT_DATA",
                message="异常工单/订单明细缺少可补发的订单商品项（order_item_id），未提交补发提案，已转人工处理。",
                error_code=None,
                transfer_reason="missing_order_items",
            )
            return
        reason = extract_labeled_text(goal, (r"补发原因", r"原因", r"reason")) or "订单异常补发"
        args = {"order_id": order_id, "items": items, "reason": str(reason)}
        verify = {"action_kind": "approval", "action_type": "RESHIP_ORDER", "anomaly_id": anomaly_id or None, "order_id": order_id}
        await self._write_action(
            session, run, state,
            tool_name="propose_reship", args=args,
            logical_id=f"reship:{order_id}:{json.dumps(items, sort_keys=True)}",
            stage="WAITING_RESHIP_APPROVAL",
            action_type="RESHIP_ORDER", verify=verify, context=context,
        )

    async def _propose_refund(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any],
        anomaly_id: str, order_id: str, context: dict[str, Any] | None,
    ) -> None:
        if not order_id or not is_uuid_text(order_id):
            await self._finish_clarification(session, run, state, "退款提案需要提供订单 ID（order_id，UUID）。")
            return
        raw_payload_items = payload.get("items")
        item_ids: list[str] = []
        if isinstance(raw_payload_items, list):
            for item in raw_payload_items:
                if isinstance(item, str) and is_uuid_text(item):
                    item_ids.append(item)
                elif isinstance(item, dict):
                    candidate = str(pick(item, "order_item_id", "item_id", "id", default="") or "")
                    if is_uuid_text(candidate):
                        item_ids.append(candidate)
        if not item_ids:
            raw_items = await self._order_items_for_action(session, run, state, goal, payload, order_id, context)
            for item in raw_items:
                candidate = str(pick(item, "order_item_id", "item_id", "id", default="") or "")
                if is_uuid_text(candidate):
                    item_ids.append(candidate)
        if not item_ids:
            await self._finish_manual(
                session, run, state,
                outcome="INSUFFICIENT_DATA",
                message="缺少可退款的订单商品项（items），未提交退款提案，已转人工处理。",
                error_code=None,
                transfer_reason="missing_refund_items",
            )
            return
        refund_type = "RETURN_REFUND" if any(word in goal for word in ("退货", "return")) else "REFUND_ONLY"
        reason_code = str(payload.get("reason_code") or "").upper()
        if reason_code not in {"BUYER_REMORSE", "QUALITY_ISSUE", "WRONG_ITEM", "LATE_DELIVERY", "MERCHANT_FAULT", "OTHER"}:
            match = re.search(r"(BUYER_REMORSE|QUALITY_ISSUE|WRONG_ITEM|LATE_DELIVERY|MERCHANT_FAULT|OTHER)", goal)
            if match:
                reason_code = match.group(1)
            else:
                anomaly_type = str(recursive_get(context or {}, ("anomaly_type", "type"), default="") or "").upper()
                reason_code = {
                    "LATE_SHIPMENT": "LATE_DELIVERY",
                    "LOGISTICS_STALLED": "LATE_DELIVERY",
                }.get(anomaly_type, "OTHER")
        args = {
            "order_id": order_id,
            "refund_type": refund_type,
            "items": item_ids,
            "reason_code": reason_code,
        }
        verify = {"action_kind": "approval", "action_type": "CREATE_REFUND", "anomaly_id": anomaly_id or None, "order_id": order_id}
        await self._write_action(
            session, run, state,
            tool_name="propose_refund", args=args,
            logical_id=f"anomaly_refund:{order_id}:{json.dumps(item_ids, sort_keys=True)}",
            stage="WAITING_ANOMALY_REFUND_APPROVAL",
            action_type="CREATE_REFUND", verify=verify, context=context,
        )

    async def _propose_compensation(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any],
        anomaly_id: str, order_id: str, context: dict[str, Any] | None,
    ) -> None:
        if not order_id or not is_uuid_text(order_id):
            await self._finish_clarification(session, run, state, "补偿提案需要提供订单 ID（order_id，UUID）。")
            return
        amount = payload.get("amount_cents")
        if not isinstance(amount, int):
            amount = extract_int(goal, (r"amount_cents", r"补偿金额（分）", r"赔付金额（分）"))
        if amount is None:
            match = re.search(r"(?:补偿|赔付)\s*(?:金额)?\s*(?:为|是|[:：=])?\s*(\d+(?:\.\d+)?)\s*元", goal)
            if match:
                amount = int(round(float(match.group(1)) * 100))
        if amount is None:
            amount = extract_int(goal, (r"补偿金额", r"赔付金额", r"金额", r"amount"))
        if amount is None or amount <= 0:
            await self._finish_clarification(session, run, state, "请提供补偿金额（amount_cents，正整数）。")
            return
        reason_code = str(payload.get("reason_code") or "").upper()
        if reason_code not in {"BUYER_REMORSE", "QUALITY_ISSUE", "WRONG_ITEM", "LATE_DELIVERY", "MERCHANT_FAULT", "OTHER"}:
            anomaly_type = str(recursive_get(context or {}, ("anomaly_type", "type"), default="") or "").upper()
            reason_code = "LATE_DELIVERY" if anomaly_type in {"LATE_SHIPMENT", "LOGISTICS_STALLED"} else "OTHER"
        args = {"order_id": order_id, "amount_cents": int(amount), "reason_code": reason_code}
        verify = {"action_kind": "approval", "action_type": "CREATE_COMPENSATION", "anomaly_id": anomaly_id or None, "order_id": order_id}
        await self._write_action(
            session, run, state,
            tool_name="propose_compensation", args=args,
            logical_id=f"anomaly_compensation:{order_id}:{amount}",
            stage="WAITING_COMPENSATION_APPROVAL",
            action_type="CREATE_COMPENSATION", verify=verify, context=context,
        )

    async def _propose_purchase(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any],
        anomaly_id: str, sku_id: str, context: dict[str, Any] | None,
    ) -> None:
        effective_sku = sku_id or str(recursive_get(context or {}, ("sku_id",), default="") or "")
        if not effective_sku or not is_uuid_text(effective_sku):
            await self._finish_clarification(session, run, state, "采购提案需要提供 SKU ID（sku_id，UUID）。")
            return
        quantity = payload.get("quantity")
        if not isinstance(quantity, int):
            quantity = extract_int(goal, (r"采购数量", r"补货数量", r"数量", r"quantity", r"qty"))
        supplier = payload.get("supplier") or extract_labeled_text(goal, (r"供应商", r"supplier"))
        expected_at = payload.get("expected_at") if isinstance(payload.get("expected_at"), str) else None
        if not expected_at:
            expected_at = extract_iso_datetime(goal, (r"预计到货", r"到货时间", r"到货日期", r"交期", r"expected_at"))
        if not expected_at:
            from app.workflows.domain_base import normalize_datetime_token
            match_date = re.search(r"20\d{2}-\d{2}-\d{2}(?:[T ]\d{2}:\d{2}(?::\d{2})?(?:Z|[+-]\d{2}:?\d{2})?)?", goal)
            if match_date:
                expected_at = normalize_datetime_token(match_date.group(0))
        if quantity is None or quantity <= 0 or not supplier or not expected_at:
            await self._finish_clarification(
                session, run, state, "采购提案缺少必填字段（数量、供应商、预计到货时间），未提交提案。"
            )
            return
        args = {"sku_id": effective_sku, "quantity": int(quantity), "supplier": str(supplier), "expected_at": expected_at}
        verify = {"action_kind": "approval", "action_type": "CREATE_PURCHASE_ORDER", "anomaly_id": anomaly_id or None, "order_id": None}
        await self._write_action(
            session, run, state,
            tool_name="propose_purchase_order", args=args,
            logical_id=f"anomaly_purchase:{effective_sku}:{quantity}:{supplier}:{expected_at}",
            stage="WAITING_ANOMALY_PURCHASE_APPROVAL",
            action_type="CREATE_PURCHASE_ORDER", verify=verify, context=context,
        )

    async def _propose_adjustment(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any],
        anomaly_id: str, sku_id: str, context: dict[str, Any] | None,
    ) -> None:
        effective_sku = sku_id or str(recursive_get(context or {}, ("sku_id",), default="") or "")
        if not effective_sku or not is_uuid_text(effective_sku):
            await self._finish_clarification(session, run, state, "库存调整提案需要提供 SKU ID（sku_id，UUID）。")
            return
        delta = payload.get("delta")
        if not isinstance(delta, int):
            delta = extract_int(goal, (r"调整数量", r"调整库存", r"库存调整", r"delta", r"增减数量"))
        if not isinstance(delta, int):
            match = re.search(r"(?:库存|数量|调整)\s*(?:数量)?\s*[:：=]?\s*([+-]\d+)", goal)
            if match:
                delta = int(match.group(1))
        reason = payload.get("reason") or extract_labeled_text(goal, (r"原因", r"reason"))
        if delta is None or int(delta) == 0 or not reason:
            await self._finish_clarification(
                session, run, state, "库存调整提案需要非零 delta 与原因 reason，未提交提案。"
            )
            return
        args = {"sku_id": effective_sku, "delta": int(delta), "reason": str(reason)}
        verify = {"action_kind": "approval", "action_type": "ADJUST_INVENTORY", "anomaly_id": anomaly_id or None, "order_id": None}
        await self._write_action(
            session, run, state,
            tool_name="propose_inventory_adjustment", args=args,
            logical_id=f"anomaly_adjust:{effective_sku}:{delta}:{reason}",
            stage="WAITING_ANOMALY_ADJUSTMENT_APPROVAL",
            action_type="ADJUST_INVENTORY", verify=verify, context=context,
        )

    # ------------------------------------------------------------- verify
    @staticmethod
    def _parse_verified(data: dict[str, Any]) -> tuple[bool, str, Any]:
        status = str(recursive_get(data, ("status", "verification_status", "result", "state"), default="") or "").upper()
        flag = recursive_get(
            data,
            ("verified", "is_verified", "valid", "passed", "success", "resolved", "is_resolved"),
            default=None,
        )
        evidence = {
            key: recursive_get(data, (key,))
            for key in ("evidence", "details", "checks", "summary", "message", "reason")
            if recursive_get(data, (key,)) is not None
        } or redact_evidence(data)
        if isinstance(flag, bool):
            return flag, status, evidence
        if isinstance(flag, str) and flag.strip().lower() in {"true", "1", "yes"}:
            return True, status, evidence
        if isinstance(flag, str) and flag.strip().lower() in {"false", "0", "no"}:
            return False, status, evidence
        return status in _VERIFIED_STATUSES, status, evidence

    async def verify_after_resume(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        pending: dict[str, Any],
        event: dict[str, Any],
    ) -> None:
        await self._verify_write_result(session, run, state, pending, event, None)

    async def _verify_write_result(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        pending: dict[str, Any],
        event: dict[str, Any] | None,
        direct_data: Any,
    ) -> None:
        verify = pending.get("verify") if isinstance(pending.get("verify"), dict) else {}
        args = pending.get("args") if isinstance(pending.get("args"), dict) else {}
        action_type = str(pending.get("action_type") or verify.get("action_type") or "ANOMALY_ACTION")
        anomaly_id = str(
            verify.get("anomaly_id")
            or args.get("anomaly_id")
            or (state.get("entities") or {}).get("anomaly_id")
            or ""
        )
        order_id = str(
            verify.get("order_id")
            or args.get("order_id")
            or (state.get("entities") or {}).get("order_id")
            or ""
        )
        event_type = event.get("event_type") if isinstance(event, dict) else None
        verification: dict[str, Any] = {
            "verified": False,
            "action_type": action_type,
            "anomaly_id": anomaly_id or None,
            "order_id": order_id or None,
            "event_type": event_type,
        }
        if anomaly_id and is_uuid_text(anomaly_id):
            result = await self._invoke_tool(
                session, run, state,
                logical_id=f"verify_anomaly_result:{anomaly_id}:{pending.get('approval_id') or action_type}",
                tool_name="verify_anomaly_result",
                args={"anomaly_id": anomaly_id},
            )
            if result.status != "OK" or not isinstance(result.data, dict):
                await self._finish_tool_failure(session, run, state, result=result, what="异常验证结果")
                return
            verified, status, evidence = self._parse_verified(result.data)
            verification.update(
                {"verified": verified, "status": status, "evidence": evidence, "tool": "verify_anomaly_result"}
            )
        elif order_id and is_uuid_text(order_id):
            result = await self._invoke_tool(
                session, run, state,
                logical_id=f"verify_order_anomaly:{order_id}:{pending.get('approval_id') or action_type}",
                tool_name="get_order_detail",
                args={"order_id": order_id},
            )
            if result.status != "OK" or not isinstance(result.data, dict):
                await self._finish_tool_failure(session, run, state, result=result, what="订单状态")
                return
            data = result.data
            status = str(recursive_get(data, ("status", "order_status"), default="") or "").upper()
            flag = recursive_get(data, ("verified", "expedited", "contacted"), default=None)
            verified = bool(flag is True or status in _VERIFIED_STATUSES)
            verification.update(
                {
                    "verified": verified,
                    "status": status,
                    "evidence": {"order_status": status, "risk_level": recursive_get(data, ("risk_level",))},
                    "tool": "get_order_detail",
                }
            )
        else:
            self._record_verification(
                state, f"{self.workflow_name}_resume_verified", False,
                {"action_type": action_type, "reason": "missing_anomaly_or_order_id"},
            )
            await self._finish_success(
                session, run, state,
                outcome=f"{action_type}_UNVERIFIED",
                content="动作已有结果，但缺少异常工单/订单标识，无法通过读工具验证，请以异常工单/业务状态为准。",
                action=action_type,
                verification={"verified": False, "reason": "missing_identifier"},
                citations=state.get("citations") or [],
            )
            return

        verified = bool(verification.get("verified"))
        status = str(verification.get("status") or "")
        self._record_verification(state, f"{self.workflow_name}_resume_verified", verified, verification)
        wf = state.setdefault(self.state_key, {})
        wf["last_verification"] = verification
        wf["stage"] = "RESUME_DONE"
        citations = state.get("citations") or []
        if verified:
            wf_goal = state.get("goal") if isinstance(state.get("goal"), str) else ""
            close_after = bool(wf.get("close_after_action")) and (
                "关闭" in wf_goal or "关闭" in (getattr(run, "goal", "") or "")
            )
            if close_after and anomaly_id and is_uuid_text(anomaly_id) and not wf.get("close_attempted"):
                wf["close_attempted"] = True
                reason = "异常处理动作已验证通过，自动关闭异常工单"
                close_args = {"anomaly_id": anomaly_id, "reason": reason}
                close_result = await self._invoke_write(
                    session, run, state,
                    logical_id=f"close_after_action:{anomaly_id}:{pending.get('approval_id') or action_type}",
                    tool_name="close_anomaly",
                    args=close_args,
                    stage="ANOMALY_CLOSED",
                )
                verification["close_result"] = close_result.data
                content = "异常处理动作已通过验证，异常工单已关闭。" + self._citation_footer(citations)
                await self._finish_success(
                    session, run, state,
                    outcome=f"{action_type}_VERIFIED_AND_CLOSED",
                    content=content,
                    action=action_type,
                    verification=verification,
                    citations=citations,
                )
                return
            content = "异常处理动作已有结果，并已通过读取工具验证。" + self._citation_footer(citations)
            await self._finish_success(
                session, run, state,
                outcome=f"{action_type}_VERIFIED",
                content=content,
                action=action_type,
                verification=verification,
                citations=citations,
            )
            return
        content = (
            f"动作/审批已有结果，但验证工具尚未确认通过（当前状态：{status or '未知'}），"
            "未声称处理成功，请以异常工单/业务状态为准。"
        ) + self._citation_footer(citations)
        await self._finish_success(
            session, run, state,
            outcome=f"{action_type}_UNVERIFIED",
            content=content,
            action=action_type,
            verification=verification,
            citations=citations,
        )


def redact_evidence(data: dict[str, Any] | None) -> dict[str, Any]:
    if not isinstance(data, dict):
        return {}
    return {key: value for key, value in data.items() if key in {"status", "verified", "message", "reason", "summary"}}


__all__ = ["AnomalyWorkflow"]
