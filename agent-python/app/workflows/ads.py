"""Ads operations workflow (T24): metrics/anomaly evidence citations, CSV import confirmation, campaign approvals."""
from __future__ import annotations

import re
from datetime import timedelta
from typing import Any

from sqlalchemy.orm import Session

from app.core.errors import ErrorCode
from app.models.entities import AgentRun
from app.runtime.time_utils import utc_now
from app.workflows.domain_base import (
    BusinessWorkflow,
    collect_uuid_values,
    extract_float,
    extract_int,
    extract_iso_datetime,
    extract_json_payload,
    extract_labeled_text,
    extract_labeled_uuid,
    extract_list,
    extract_time_range,
    first_uuid_text,
    is_uuid_text,
    kv_text,
    normalize_datetime_token,
    pick,
    recursive_get,
)

_METRIC_KEYS = (
    "impressions",
    "clicks",
    "spend_cents",
    "conversions",
    "revenue_cents",
    "ctr",
    "cpc",
    "cvr",
    "roas",
)


class AdsWorkflow(BusinessWorkflow):
    workflow_name = "ads_ops"
    skill_id = "ads_ops"
    state_key = "ads_workflow"
    domain = "ADS"

    def _common_ids(self, goal: str, payload: dict[str, Any], state: dict[str, Any]) -> tuple[str, str, str]:
        entities = state.get("entities") or {}
        payload = payload or {}
        campaign_id = (
            str(payload.get("campaign_id") or "")
            or str(entities.get("campaign_id") or "")
            or extract_labeled_uuid(goal, (r"广告\s*(?:活动|计划)?\s*(?:ID|id|编号)?", r"campaign[_\s-]?id"))
        )
        finding_id = (
            str(payload.get("finding_id") or "")
            or str(entities.get("finding_id") or "")
            or extract_labeled_uuid(goal, (r"异常发现\s*(?:ID|id|编号)?", r"finding[_\s-]?id"))
        )
        batch_id = (
            str(payload.get("batch_id") or "")
            or str(entities.get("batch_id") or "")
            or extract_labeled_uuid(goal, (r"导入\s*批次\s*(?:ID|id|编号)?", r"批次\s*(?:ID|id|编号)?", r"batch[_\s-]?id"))
        )
        return campaign_id, finding_id, batch_id

    def _time_range(self, goal: str, payload: dict[str, Any]) -> tuple[str | None, str | None]:
        start = payload.get("from") if isinstance(payload.get("from"), str) else None
        end = payload.get("to") if isinstance(payload.get("to"), str) else None
        if not start or not end:
            parsed_start, parsed_end = extract_time_range(goal)
            start = start or parsed_start
            end = end or parsed_end
        if not start or not end:
            match = re.search(r"(?:近|最近|last)\s*(\d+)\s*(?:天|days?)", goal, re.I)
            if match:
                days = max(1, int(match.group(1)))
                now = utc_now().replace(microsecond=0)
                start = normalize_datetime_token((now - timedelta(days=days)).date().isoformat())
                end = normalize_datetime_token(now.date().isoformat())
        return normalize_datetime_token(start) if start else None, normalize_datetime_token(end) if end else None

    async def execute_new(self, session: Session, run: AgentRun, state: dict[str, Any]) -> None:
        goal = run.goal or ""
        lowered = goal.lower()
        payload = extract_json_payload(goal) or {}
        campaign_id, finding_id, batch_id = self._common_ids(goal, payload, state)
        if not state.get("allowed_tools"):
            await self._finish_manual(
                session,
                run,
                state,
                outcome="PERMISSION_DENIED",
                message="当前角色没有广告运营 Skill 权限，未执行任何读写操作。",
                error_code=ErrorCode.FORBIDDEN.value,
            )
            return
        is_import = any(
            word in lowered for word in ("导入广告", "导入 csv", "导入csv", "广告导入", "import_ads", "导入批次")
        )
        is_import_status = any(word in lowered for word in ("导入状态", "批次状态", "get_ad_import_status"))
        is_resume = any(word in lowered for word in ("恢复广告", "启用广告", "恢复投放", "resume_ad", "resume_campaign"))
        is_pause = any(word in lowered for word in ("暂停广告", "暂停投放", "暂停活动", "pause_ad", "pause_campaign"))
        is_budget = "预算" in goal or any(word in lowered for word in ("budget", "new_budget"))
        is_low_roas = any(
            word in lowered for word in ("低roas", "低 roas", "低效广告", "低效活动", "find_low_roas", "roas 低")
        )
        is_explain = any(
            word in lowered for word in ("解释广告异常", "广告异常", "诊断广告", "异常原因", "explain_ad_anomaly")
        )
        is_performance = any(
            word in lowered for word in ("广告表现", "广告数据", "广告指标", "投放表现", "广告分析", "query_ad_performance")
        )
        if (
            not campaign_id
            and not finding_id
            and not batch_id
            and (is_resume or is_pause or is_budget or is_explain or is_performance)
        ):
            blocked = collect_uuid_values(payload, exclude_keys=("campaign_id",))
            entities = state.get("entities") or {}
            for key in (
                "product_id", "sku_id", "activity_id", "coupon_id", "order_id",
                "anomaly_id", "batch_id", "finding_id",
            ):
                value = entities.get(key)
                if isinstance(value, str) and is_uuid_text(value):
                    blocked.add(value.lower())
            candidate = first_uuid_text(goal, exclude=blocked)
            if candidate:
                campaign_id = candidate
                entities["campaign_id"] = candidate
        if is_import:
            await self._import_csv(session, run, state, goal, payload, batch_id)
            return
        if is_import_status:
            await self._import_status(session, run, state, goal, payload, batch_id)
            return
        if is_resume:
            await self._resume_campaign(session, run, state, goal, payload, campaign_id)
            return
        if is_pause:
            await self._pause_campaign(session, run, state, goal, payload, campaign_id)
            return
        if is_budget:
            await self._budget_change(session, run, state, goal, payload, campaign_id)
            return
        if is_low_roas:
            await self._low_roas(session, run, state, goal, payload)
            return
        if is_explain:
            await self._explain_anomaly(session, run, state, goal, payload, campaign_id, finding_id)
            return
        if is_performance:
            await self._performance(session, run, state, goal, payload, campaign_id)
            return
        if campaign_id and any(word in lowered for word in ("分析", "诊断", "检查")):
            await self._explain_anomaly(session, run, state, goal, payload, campaign_id, finding_id)
            return
        if finding_id:
            await self._explain_anomaly(session, run, state, goal, payload, campaign_id, finding_id)
            return
        await self._finish_clarification(
            session,
            run,
            state,
            "请明确广告操作：查询表现（需时间范围）、低 ROAS 活动、异常解释、批次状态、导入 CSV、暂停/恢复活动或调整预算。",
        )

    # ------------------------------------------------------------- writes
    async def _import_csv(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], batch_id: str
    ) -> None:
        if not batch_id or not is_uuid_text(batch_id):
            await self._finish_clarification(session, run, state, "请提供广告 CSV 导入批次 ID（batch_id，UUID）。")
            return
        mode = payload.get("import_mode")
        if not isinstance(mode, str):
            mode = extract_labeled_text(goal, (r"导入模式", r"import_mode", r"模式"))
            if mode:
                mode = mode.upper().strip()
        if mode not in {"REJECT_DUPLICATE", "OVERWRITE", "APPEND_NEW_ONLY"}:
            if any(word in goal.lower() for word in ("覆盖", "overwrite")):
                mode = "OVERWRITE"
            elif any(word in goal.lower() for word in ("仅新增", "append_new_only", "append")):
                mode = "APPEND_NEW_ONLY"
            else:
                mode = "REJECT_DUPLICATE"
        args = {"batch_id": batch_id, "import_mode": mode}
        analysis = await self._model_analyze(
            session, run, state, purpose="ads_import", facts={"action": "import_ads_csv", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        verify = {"action_kind": "import", "batch_id": batch_id}
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"import_ads:{batch_id}:{mode}",
            tool_name="import_ads_csv",
            args=args,
            stage="WAITING_IMPORT_CONFIRMATION",
            verify=verify,
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": "IMPORT_ADS_CSV", "args": args, "verify": verify},
            None,
            result.data,
        )

    async def _pause_campaign(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], campaign_id: str
    ) -> None:
        if not campaign_id or not is_uuid_text(campaign_id):
            await self._finish_clarification(session, run, state, "请提供要暂停的广告活动 ID（campaign_id，UUID）。")
            return
        args: dict[str, Any] = {"campaign_id": campaign_id}
        expected = payload.get("expected_version")
        if not isinstance(expected, int):
            expected = extract_int(goal, (r"expected_version", r"期望版本", r"活动版本"))
        if expected is not None:
            args["expected_version"] = expected
        analysis = await self._model_analyze(
            session, run, state, purpose="ads_pause", facts={"action": "propose_campaign_pause", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        verify = {"action_kind": "pause", "campaign_id": campaign_id}
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"pause_campaign:{campaign_id}:{expected or '-'}",
            tool_name="propose_campaign_pause",
            args=args,
            stage="WAITING_PAUSE_APPROVAL",
            verify=verify,
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": "PAUSE_AD_CAMPAIGN", "args": args, "verify": verify},
            None,
            result.data,
        )

    async def _budget_change(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], campaign_id: str
    ) -> None:
        if not campaign_id or not is_uuid_text(campaign_id):
            await self._finish_clarification(session, run, state, "请提供要调整预算的广告活动 ID（campaign_id，UUID）。")
            return
        budget = payload.get("new_budget_cents")
        if not isinstance(budget, int):
            budget = extract_int(goal, (r"new_budget_cents", r"新预算（分）", r"预算（分）"))
        if budget is None:
            match = re.search(r"(?:新预算|预算|调整为|修改为)\s*(?:为|是|[:：=])?\s*(\d+(?:\.\d+)?)\s*元", goal)
            if match:
                budget = int(round(float(match.group(1)) * 100))
        if budget is None:
            match = re.search(r"预算\s*(?:调整|修改|变更|设置)?\s*(?:为|到|至|[:：=])?\s*(\d+)", goal)
            if match:
                budget = int(match.group(1))
        if budget is None:
            budget = extract_int(goal, (r"新预算", r"预算", r"new_budget"))
        if budget is None or budget <= 0:
            await self._finish_clarification(session, run, state, "请提供新的广告预算金额（new_budget_cents，正整数）。")
            return
        args: dict[str, Any] = {"campaign_id": campaign_id, "new_budget_cents": int(budget)}
        expected = payload.get("expected_version")
        if not isinstance(expected, int):
            expected = extract_int(goal, (r"expected_version", r"期望版本", r"活动版本"))
        if expected is not None:
            args["expected_version"] = expected
        analysis = await self._model_analyze(
            session, run, state, purpose="ads_budget", facts={"action": "propose_campaign_budget_change", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        verify = {"action_kind": "budget", "campaign_id": campaign_id, "new_budget_cents": int(budget)}
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"budget:{campaign_id}:{budget}",
            tool_name="propose_campaign_budget_change",
            args=args,
            stage="WAITING_BUDGET_APPROVAL",
            verify=verify,
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": "UPDATE_AD_CAMPAIGN_BUDGET", "args": args, "verify": verify},
            None,
            result.data,
        )

    async def _resume_campaign(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], campaign_id: str
    ) -> None:
        if not campaign_id or not is_uuid_text(campaign_id):
            await self._finish_clarification(session, run, state, "请提供要恢复的广告活动 ID（campaign_id，UUID）。")
            return
        args: dict[str, Any] = {"campaign_id": campaign_id}
        expected = payload.get("expected_version")
        if not isinstance(expected, int):
            expected = extract_int(goal, (r"expected_version", r"期望版本", r"活动版本"))
        if expected is not None:
            args["expected_version"] = expected
        analysis = await self._model_analyze(
            session, run, state, purpose="ads_resume", facts={"action": "resume_ad_campaign", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        verify = {"action_kind": "resume", "campaign_id": campaign_id}
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"resume_campaign:{campaign_id}:{expected or '-'}",
            tool_name="resume_ad_campaign",
            args=args,
            stage="WAITING_RESUME_CONFIRMATION",
            verify=verify,
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": "RESUME_AD_CAMPAIGN", "args": args, "verify": verify},
            None,
            result.data,
        )

    # ------------------------------------------------------------- reads
    async def _import_status(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], batch_id: str
    ) -> None:
        if not batch_id or not is_uuid_text(batch_id):
            await self._finish_clarification(session, run, state, "请提供导入批次 ID（batch_id，UUID）。")
            return
        result = await self._invoke_tool(
            session, run, state,
            logical_id=f"ad_import_status:{batch_id}",
            tool_name="get_ad_import_status",
            args={"batch_id": batch_id},
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="广告导入批次状态")
            return
        data = result.data
        content = "广告导入批次状态：" + kv_text(
            [
                ("批次", batch_id),
                ("状态", recursive_get(data, ("status", "import_status", "state"))),
                ("导入模式", recursive_get(data, ("import_mode",))),
                ("总行数", recursive_get(data, ("total_rows", "total"))),
                ("成功行数", recursive_get(data, ("success_rows", "success"))),
                ("错误行数", recursive_get(data, ("error_rows", "errors"))),
            ]
        )
        analysis = await self._model_analyze(
            session, run, state, purpose="ads_import_status", facts={"batch_id": batch_id, "data": data}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome="AD_IMPORT_STATUS", content=content, action="get_ad_import_status"
        )

    async def _low_roas(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any]
    ) -> None:
        args: dict[str, Any] = {}
        target = payload.get("target_roas")
        if not isinstance(target, (int, float)):
            target = extract_float(goal, (r"target_roas", r"目标\s*roas", r"roas\s*阈值", r"目标ROAS"))
        if target is not None:
            args["target_roas"] = float(target)
        start, end = self._time_range(goal, payload)
        if start and end:
            args["from"], args["to"] = start, end
        result = await self._invoke_tool(
            session, run, state,
            logical_id=f"low_roas:{target or '-'}:{start or '-'}:{end or '-'}",
            tool_name="find_low_roas_campaigns",
            args=args,
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="低 ROAS 广告活动")
            return
        campaigns = extract_list(result.data, ("campaigns", "items", "list", "records"))
        lines = []
        for item in campaigns[:10]:
            if isinstance(item, dict):
                lines.append(
                    kv_text(
                        [
                            ("活动", pick(item, "campaign_id", "id", "name")),
                            ("ROAS", pick(item, "roas")),
                            ("花费(分)", pick(item, "spend_cents", "spend")),
                            ("收入(分)", pick(item, "revenue_cents", "revenue")),
                            ("转化", pick(item, "conversions")),
                        ]
                    )
                )
        if not campaigns:
            content = "未查询到低 ROAS 广告活动或样本不足，无法给出进一步结论（不编造指标）。"
            outcome = "INSUFFICIENT_DATA"
        else:
            content = (
                f"低 ROAS 广告活动共 {len(campaigns)} 条"
                + (f"（时间范围：{start} ~ {end}，目标 ROAS：{target}）" if start or target is not None else "")
                + "。\n"
                + "\n".join(lines)
            )
            outcome = "LOW_ROAS_CAMPAIGNS"
        analysis = await self._model_analyze(
            session, run, state, purpose="ads_low_roas",
            facts={"args": args, "campaigns": campaigns[:10], "count": len(campaigns), "data": result.data},
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action="find_low_roas_campaigns"
        )

    async def _explain_anomaly(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        goal: str,
        payload: dict[str, Any],
        campaign_id: str,
        finding_id: str,
    ) -> None:
        args: dict[str, Any] = {}
        if campaign_id and is_uuid_text(campaign_id):
            args["campaign_id"] = campaign_id
        if finding_id and is_uuid_text(finding_id):
            args["finding_id"] = finding_id
        if not args:
            await self._finish_clarification(session, run, state, "请提供广告活动 ID 或异常发现 ID（campaign_id/finding_id）。")
            return
        result = await self._invoke_tool(
            session, run, state,
            logical_id=f"explain_ad_anomaly:{campaign_id or finding_id}",
            tool_name="explain_ad_anomaly",
            args=args,
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="广告异常解释")
            return
        data = result.data
        evidence_keys = (
            "evidence", "metrics", "metrics_summary", "findings", "finding_count", "finding",
            "reasons", "causes", "explanation", "summary",
        )
        evidence = {key: recursive_get(data, (key,)) for key in evidence_keys if recursive_get(data, (key,)) is not None}
        if not evidence and not data:
            content = "广告异常解释接口未返回足够证据，无法给出结论（不编造原因）。"
            outcome = "INSUFFICIENT_DATA"
            citations: list[dict[str, Any]] = []
        else:
            status = recursive_get(data, ("status", "campaign_status", "state"))
            evidence_text = kv_text(
                [
                    ("活动", campaign_id or finding_id),
                    ("状态", status),
                    ("指标", recursive_get(data, ("metrics", "metrics_summary"))),
                    ("证据/原因", evidence),
                ]
            )
            content = "广告异常分析（引用工具证据）：" + (evidence_text or "接口返回数据缺少可引用指标，样本不足。")
            outcome = "AD_ANOMALY_EXPLAINED"
            citations = [{"source": "explain_ad_anomaly", "tool": "explain_ad_anomaly", "data": evidence}] if evidence else []
        analysis = await self._model_analyze(
            session, run, state, purpose="ads_explain_anomaly", facts={"args": args, "data": data}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action="explain_ad_anomaly", citations=citations
        )

    async def _performance(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], campaign_id: str
    ) -> None:
        start, end = self._time_range(goal, payload)
        if not start or not end:
            await self._finish_clarification(
                session, run, state, "查询广告表现需要明确统计时间范围（from/to，例如 2026-12-01 到 2026-12-07）。"
            )
            return
        args: dict[str, Any] = {"from": start, "to": end}
        if campaign_id and is_uuid_text(campaign_id):
            args["campaign_id"] = campaign_id
        product_id = payload.get("product_id") or (state.get("entities") or {}).get("product_id")
        if isinstance(product_id, str) and is_uuid_text(product_id):
            args["product_id"] = product_id
        metrics = payload.get("metrics")
        if isinstance(metrics, list) and metrics:
            args["metrics"] = [str(item) for item in metrics if str(item) in _METRIC_KEYS]
        result = await self._invoke_tool(
            session, run, state,
            logical_id=f"ad_performance:{start}:{end}:{campaign_id or '-'}",
            tool_name="query_ad_performance",
            args=args,
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="广告表现")
            return
        data = result.data
        metrics_seen = {
            key: recursive_get(data, (key,))
            for key in _METRIC_KEYS
            if recursive_get(data, (key,)) is not None
        }
        rows = extract_list(data, ("rows", "items", "records", "campaigns"))
        if not metrics_seen and not rows:
            content = f"广告表现接口在统计区间 {start} ~ {end} 未返回足够指标/样本，无法得出结论（不编造数据）。"
            outcome = "INSUFFICIENT_DATA"
        else:
            if not metrics_seen and rows and isinstance(rows[0], dict):
                metrics_seen = {key: rows[0].get(key) for key in _METRIC_KEYS if rows[0].get(key) is not None}
            content = (
                f"广告表现（统计时间范围：{start} ~ {end}）："
                + (kv_text(list(metrics_seen.items())) if metrics_seen else f"返回 {len(rows)} 条记录，但缺少标准指标字段，样本不足。")
            )
            outcome = "AD_PERFORMANCE"
        citations = [{"source": "query_ad_performance", "from": start, "to": end, "metrics": metrics_seen}]
        analysis = await self._model_analyze(
            session, run, state, purpose="ads_performance", facts={"args": args, "data": data}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action="query_ad_performance", citations=citations
        )

    # ------------------------------------------------------------- verify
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
        kind = str(verify.get("action_kind") or "pause")
        args = pending.get("args") if isinstance(pending.get("args"), dict) else {}
        action_type = str(pending.get("action_type") or kind)
        event_type = event.get("event_type") if isinstance(event, dict) else None
        if kind == "import":
            batch_id = str(verify.get("batch_id") or args.get("batch_id") or pick(state.get("entities") or {}, "batch_id") or "")
            if not batch_id or not is_uuid_text(batch_id):
                await self._finish_success(
                    session, run, state,
                    outcome="IMPORT_UNVERIFIED",
                    content="广告导入确认已有结果，但缺少批次标识无法验证，请以导入批次状态为准。",
                    action=action_type,
                    verification={"verified": False, "batch_id": None},
                )
                return
            result = await self._invoke_tool(
                session, run, state,
                logical_id=f"verify_import:{batch_id}:{pending.get('approval_id') or action_type}",
                tool_name="get_ad_import_status",
                args={"batch_id": batch_id},
            )
            if result.status != "OK" or not isinstance(result.data, dict):
                await self._finish_tool_failure(session, run, state, result=result, what="广告导入批次状态")
                return
            status = str(recursive_get(result.data, ("status", "import_status", "state"), default="") or "").upper()
            verified = status in {"APPLIED", "IMPORTED", "COMPLETED", "SUCCESS", "DONE"}
            verification = {"verified": verified, "batch_id": batch_id, "status": status, "event_type": event_type}
            self._record_verification(state, f"{self.workflow_name}_resume_verified", verified, verification)
            state.setdefault(self.state_key, {})["last_verification"] = verification
            state.setdefault(self.state_key, {})["stage"] = "RESUME_DONE"
            content = (
                f"广告 CSV 导入已执行，并已通过读取导入批次状态验证（状态：{status}）。"
                if verified
                else f"导入确认流程已有结果，但批次状态为 {status or '未知'}，尚未验证为 APPLIED，请以批次状态为准。"
            )
            await self._finish_success(
                session, run, state,
                outcome="IMPORT_VERIFIED" if verified else "IMPORT_UNVERIFIED",
                content=content, action=action_type, verification=verification,
            )
            return

        campaign_id = str(verify.get("campaign_id") or args.get("campaign_id") or pick(state.get("entities") or {}, "campaign_id") or "")
        if not campaign_id or not is_uuid_text(campaign_id):
            await self._finish_success(
                session, run, state,
                outcome="ACTION_UNVERIFIED",
                content="广告活动动作已有结果，但缺少活动标识无法验证，请以广告活动状态为准。",
                action=action_type,
                verification={"verified": False, "campaign_id": None},
            )
            return
        result = await self._invoke_tool(
            session, run, state,
            logical_id=f"verify_ad_campaign:{campaign_id}:{pending.get('approval_id') or action_type}",
            tool_name="explain_ad_anomaly",
            args={"campaign_id": campaign_id},
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="广告活动状态")
            return
        data = result.data
        status = str(recursive_get(data, ("status", "campaign_status", "state"), default="") or "").upper()
        verification: dict[str, Any] = {
            "verified": False,
            "campaign_id": campaign_id,
            "status": status,
            "event_type": event_type,
            "action_kind": kind,
        }
        if kind == "pause":
            verified = status in {"PAUSED", "STOPPED", "DISABLED"}
            outcome = "CAMPAIGN_PAUSED" if verified else "CAMPAIGN_PAUSE_UNVERIFIED"
            content = (
                "广告活动已暂停，并已通过读取活动状态验证。"
                if verified
                else f"暂停审批流程已有结果，但活动状态为 {status or '未知'}，尚未验证为 PAUSED，请以广告活动状态为准。"
            )
        elif kind == "resume":
            verified = status in {"ACTIVE", "ENABLED", "RUNNING", "ONLINE"}
            outcome = "CAMPAIGN_RESUMED" if verified else "CAMPAIGN_RESUME_UNVERIFIED"
            content = (
                "广告活动已恢复，并已通过读取活动状态验证。"
                if verified
                else f"恢复确认流程已有结果，但活动状态为 {status or '未知'}，尚未验证为 ACTIVE，请以广告活动状态为准。"
            )
        elif kind == "budget":
            expected_budget = verify.get("new_budget_cents") or args.get("new_budget_cents")
            observed_budget = recursive_get(data, ("budget_cents", "new_budget_cents", "daily_budget_cents", "budget"))
            try:
                verified = (
                    observed_budget is not None
                    and expected_budget is not None
                    and int(observed_budget) == int(expected_budget)
                )
                verification["expected_budget_cents"] = int(expected_budget) if expected_budget is not None else None
                verification["observed_budget_cents"] = int(observed_budget) if observed_budget is not None else None
            except (TypeError, ValueError):
                verified = False
            outcome = "CAMPAIGN_BUDGET_UPDATED" if verified else "CAMPAIGN_BUDGET_UNVERIFIED"
            content = (
                "广告活动预算已更新，并已通过读取活动预算验证。"
                if verified
                else "预算审批流程已有结果，但未读取到与新预算一致的数值，尚未验证成功，请以广告活动配置为准。"
            )
        else:
            verified = status not in {"", "UNKNOWN"} and status in {"PAUSED", "ACTIVE", "ENABLED", "PAUSED_BY_APPROVAL"}
            outcome = "AD_ACTION_VERIFIED" if verified else "AD_ACTION_UNVERIFIED"
            content = (
                "广告活动动作已通过读取活动状态验证。"
                if verified
                else f"广告活动动作已有结果，当前状态为 {status or '未知'}，未验证成功，请以广告活动状态为准。"
            )
        verification["verified"] = verified
        self._record_verification(state, f"{self.workflow_name}_resume_verified", verified, verification)
        state.setdefault(self.state_key, {})["last_verification"] = verification
        state.setdefault(self.state_key, {})["stage"] = "RESUME_DONE"
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action=action_type, verification=verification
        )


__all__ = ["AdsWorkflow"]
