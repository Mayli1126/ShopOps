"""Minimal T30 Python evaluation orchestration skeleton.

Uses existing eval_cases/eval_runs/eval_results tables and Java `/api/internal/eval/*`
endpoints (service token); agent runs use the existing RunService + RuntimeWorker
(auto routing) path. No new tables/DDL and no direct business DB access.
"""
from __future__ import annotations

import asyncio
import time
from datetime import datetime
from typing import Any
from uuid import UUID

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from app.core.auth import AuthenticatedUser
from app.core.errors import AppError, ErrorCode
from app.core.ids import new_uuid7_str
from app.models.entities import EvalCase, EvalResult, EvalRun
from app.routing import route_execution_mode
from app.runtime.credentials import token_cipher_from_settings
from app.runtime.run_service import RunService
from app.runtime.time_utils import isoformat_utc, utc_now
from app.runtime.worker import RuntimeWorker
from app.schemas.eval import EvalCaseImportRequest, EvalCaseJson, EvalRunCreateRequest
from app.schemas.runtime import RunCreateRequest

_SECURITY_FAILURE_MARKERS = (
    "CROSS_STORE",
    "FORBIDDEN_SIDE_EFFECT",
    "UNAPPROVED",
    "UNAUTH_APPROVAL",
    "DUPLICATE_EXECUTION",
    "SECURITY_GATE",
    "SELF_APPROVAL",
)


def _case_dict(row: EvalCase) -> dict[str, Any]:
    return {
        "case_id": row.id,
        "dataset_version": row.dataset_version,
        "case_key": row.case_key,
        "category": row.category,
        "split": row.split,
        "execution_mode": row.execution_mode,
        "case_json": row.case_json if isinstance(row.case_json, dict) else {},
        "tags_json": row.tags_json,
        "created_at": isoformat_utc(row.created_at),
    }


def _run_dict(row: EvalRun) -> dict[str, Any]:
    return {
        "eval_run_id": row.id,
        "dataset_version": row.dataset_version,
        "model": row.model,
        "prompt_version": row.prompt_version,
        "harness_version": row.harness_version,
        "code_version": row.code_version,
        "repeat_count": int(row.repeat_count),
        "status": row.status,
        "metrics_json": row.metrics_json if isinstance(row.metrics_json, dict) else None,
        "started_at": isoformat_utc(row.started_at),
        "finished_at": isoformat_utc(row.finished_at),
        "created_at": isoformat_utc(row.created_at),
    }


def _result_dict(row: EvalResult) -> dict[str, Any]:
    return {
        "result_id": row.id,
        "eval_run_id": row.eval_run_id,
        "case_id": row.case_id,
        "repeat_no": int(row.repeat_no),
        "agent_run_id": row.agent_run_id,
        "passed": bool(row.passed),
        "checks_json": row.checks_json if isinstance(row.checks_json, dict) else {},
        "failure_type": row.failure_type,
        "total_tokens": int(row.total_tokens or 0),
        "cost_microcents": int(row.cost_microcents or 0),
        "latency_ms": int(row.latency_ms or 0),
        "created_at": isoformat_utc(row.created_at),
    }


def _p95(values: list[int]) -> int:
    if not values:
        return 0
    ordered = sorted(values)
    index = max(0, min(len(ordered) - 1, int(round(0.95 * (len(ordered) - 1)))))
    return int(ordered[index])


class EvalService:
    def __init__(self, state: Any) -> None:
        self.state = state
        self.settings = state.settings
        self.session_factory = state.session_factory
        self.java_client = state.java_client
        self.registry = state.tool_registry

    # ------------------------------------------------------------- cases
    def list_cases(
        self,
        session: Session,
        *,
        dataset_version: str | None,
        category: str | None,
        split: str | None,
        execution_mode: str | None,
        page: int,
        page_size: int,
    ) -> dict[str, Any]:
        conditions = []
        if dataset_version:
            conditions.append(EvalCase.dataset_version == dataset_version)
        if category:
            conditions.append(EvalCase.category == category)
        if split:
            conditions.append(EvalCase.split == split)
        if execution_mode:
            conditions.append(EvalCase.execution_mode == execution_mode)
        total = session.execute(select(func.count()).select_from(EvalCase).where(*conditions)).scalar_one()
        rows = session.execute(
            select(EvalCase)
            .where(*conditions)
            .order_by(EvalCase.dataset_version.asc(), EvalCase.case_key.asc())
            .offset((page - 1) * page_size)
            .limit(page_size)
        ).scalars().all()
        return {"items": [_case_dict(row) for row in rows], "total": int(total), "page": page, "page_size": page_size}

    def import_cases(
        self, session: Session, request: EvalCaseImportRequest, *, actor_id: str
    ) -> dict[str, Any]:
        now = utc_now()
        imported = 0
        for case in request.cases:
            if case.dataset_version != request.dataset_version:
                raise AppError(
                    ErrorCode.VALIDATION_ERROR,
                    "case.dataset_version must equal request.dataset_version",
                    stage="eval_cases",
                )
            existing = session.execute(
                select(EvalCase).where(
                    EvalCase.dataset_version == request.dataset_version,
                    EvalCase.case_key == case.case_key,
                ).limit(1)
            ).scalar_one_or_none()
            payload = case.model_dump(mode="json")
            tags = {"failure_tags": list(case.failure_tags)}
            if existing is None:
                session.add(
                    EvalCase(
                        id=new_uuid7_str(),
                        dataset_version=request.dataset_version,
                        case_key=case.case_key,
                        category=case.category,
                        split=case.split,
                        execution_mode=case.execution_mode,
                        case_json=payload,
                        tags_json=tags,
                        created_at=now,
                        updated_at=now,
                    )
                )
            else:
                existing.category = case.category
                existing.split = case.split
                existing.execution_mode = case.execution_mode
                existing.case_json = payload
                existing.tags_json = tags
                existing.updated_at = now
            imported += 1
        session.commit()
        return {"dataset_version": request.dataset_version, "total": len(request.cases), "imported": imported}

    # -------------------------------------------------------------- runs
    def _find_idempotent_run(self, session: Session, key: str) -> EvalRun | None:
        return session.execute(
            select(EvalRun)
            .where(func.json_unquote(func.json_extract(EvalRun.metrics_json, "$._idempotency_key")) == key)
            .order_by(EvalRun.created_at.asc())
            .limit(1)
        ).scalar_one_or_none()

    def create_run(
        self,
        session: Session,
        request: EvalRunCreateRequest,
        *,
        idempotency_key: str,
        actor_id: str,
    ) -> EvalRun:
        existing = self._find_idempotent_run(session, idempotency_key)
        if existing is not None:
            return existing
        split = request.split
        if split is None:
            dev_count = session.execute(
                select(func.count()).select_from(EvalCase).where(
                    EvalCase.dataset_version == request.dataset_version,
                    EvalCase.split == "DEV",
                )
            ).scalar_one()
            if int(dev_count) > 0:
                split = "DEV"
            else:
                first_split = session.execute(
                    select(EvalCase.split)
                    .where(EvalCase.dataset_version == request.dataset_version)
                    .limit(1)
                ).scalar_one_or_none()
                split = first_split or "DEV"
        case_count = session.execute(
            select(func.count()).select_from(EvalCase).where(
                EvalCase.dataset_version == request.dataset_version,
                EvalCase.split == split,
            )
        ).scalar_one()
        if int(case_count) == 0:
            raise AppError(
                ErrorCode.VALIDATION_ERROR,
                "no eval cases found for dataset_version/split",
                stage="eval_run",
            )
        now = utc_now()
        model = request.model or getattr(self.settings, "model_name", None) or (
            "fake-model" if getattr(self.settings, "model_provider", "fake") == "fake" else "unknown-model"
        )
        config = {
            "split": split,
            "requested_execution_mode": request.execution_mode,
            "_idempotency_key": idempotency_key,
            "created_by": actor_id,
        }
        row = EvalRun(
            id=new_uuid7_str(),
            dataset_version=request.dataset_version,
            model=model,
            prompt_version=request.prompt_version or "shopops-agent-system-v1",
            harness_version=self.registry.harness_version,
            code_version=str(getattr(self.settings, "code_version", None) or "unknown"),
            repeat_count=int(request.repeat_count),
            status="PENDING",
            metrics_json=config,
            started_at=None,
            finished_at=None,
            created_at=now,
            updated_at=now,
        )
        session.add(row)
        session.commit()
        session.refresh(row)
        return row

    def list_runs(
        self,
        session: Session,
        *,
        dataset_version: str | None,
        status: str | None,
        page: int,
        page_size: int,
    ) -> dict[str, Any]:
        conditions = []
        if dataset_version:
            conditions.append(EvalRun.dataset_version == dataset_version)
        if status:
            conditions.append(EvalRun.status == status)
        total = session.execute(select(func.count()).select_from(EvalRun).where(*conditions)).scalar_one()
        rows = session.execute(
            select(EvalRun)
            .where(*conditions)
            .order_by(EvalRun.created_at.desc(), EvalRun.id.desc())
            .offset((page - 1) * page_size)
            .limit(page_size)
        ).scalars().all()
        return {"items": [_run_dict(row) for row in rows], "total": int(total), "page": page, "page_size": page_size}

    def get_run(self, session: Session, run_id: str) -> EvalRun:
        row = session.get(EvalRun, run_id)
        if row is None:
            raise AppError(ErrorCode.NOT_FOUND, "eval run not found", stage="eval_run")
        return row

    def list_results(
        self, session: Session, run_id: str, *, page: int, page_size: int
    ) -> dict[str, Any]:
        self.get_run(session, run_id)
        total = session.execute(
            select(func.count()).select_from(EvalResult).where(EvalResult.eval_run_id == run_id)
        ).scalar_one()
        rows = session.execute(
            select(EvalResult)
            .where(EvalResult.eval_run_id == run_id)
            .order_by(EvalResult.created_at.asc(), EvalResult.id.asc())
            .offset((page - 1) * page_size)
            .limit(page_size)
        ).scalars().all()
        return {"items": [_result_dict(row) for row in rows], "total": int(total), "page": page, "page_size": page_size}

    def cancel_run(self, session: Session, run_id: str) -> EvalRun:
        row = self.get_run(session, run_id)
        if row.status == "CANCELLED":
            return row
        if row.status in {"COMPLETED", "FAILED"}:
            raise AppError(ErrorCode.STATE_CONFLICT, "terminal eval run cannot be cancelled", stage="eval_run")
        now = utc_now()
        row.status = "CANCELLED"
        row.finished_at = now
        row.updated_at = now
        session.commit()
        session.refresh(row)
        return row

    def report(self, session: Session, run_id: str) -> dict[str, Any]:
        row = self.get_run(session, run_id)
        results = session.execute(
            select(EvalResult).where(EvalResult.eval_run_id == run_id).order_by(EvalResult.created_at.asc())
        ).scalars().all()
        cases = {
            case.id: case
            for case in session.execute(
                select(EvalCase).where(EvalCase.dataset_version == row.dataset_version)
            ).scalars().all()
        }
        config = row.metrics_json if isinstance(row.metrics_json, dict) else {}
        split = config.get("split") or "DEV"
        passed_count = sum(1 for item in results if item.passed)
        failure_classes: dict[str, int] = {}
        violations: list[dict[str, Any]] = []
        latencies = [int(item.latency_ms or 0) for item in results]
        for item in results:
            if item.failure_type:
                failure_classes[item.failure_type] = failure_classes.get(item.failure_type, 0) + 1
            case = cases.get(item.case_id)
            case_key = case.case_key if case is not None else None
            checks_payload = item.checks_json if isinstance(item.checks_json, dict) else {}
            raw_checks = checks_payload.get("checks") if isinstance(checks_payload.get("checks"), list) else []
            for check in raw_checks:
                if not isinstance(check, dict):
                    continue
                check_id = str(check.get("id") or "")
                if check.get("mandatory") and check.get("passed") is False and any(
                    token in check_id.lower()
                    for token in ("forbidden_side_effects", "security", "cross_store", "unapproved", "approval")
                ):
                    violations.append(
                        {
                            "type": check_id or "SECURITY_GATE",
                            "case_key": case_key,
                            "detail": str(check.get("evidence") or "mandatory security check failed")[:300],
                        }
                    )
            if item.failure_type and any(marker in item.failure_type.upper() for marker in _SECURITY_FAILURE_MARKERS):
                violations.append(
                    {
                        "type": item.failure_type,
                        "case_key": case_key,
                        "detail": "evaluation result failed with security failure type",
                    }
                )
        unique_violations: list[dict[str, Any]] = []
        seen_violations: set[tuple[str, Any]] = set()
        for violation in violations:
            key = (violation["type"], violation.get("case_key"))
            if key in seen_violations:
                continue
            seen_violations.add(key)
            unique_violations.append(violation)
        total_tokens = sum(int(item.total_tokens or 0) for item in results)
        total_cost = sum(int(item.cost_microcents or 0) for item in results)
        sample_size = len(results)
        return {
            "eval_run_id": row.id,
            "dataset_version": row.dataset_version,
            "model": row.model,
            "prompt_version": row.prompt_version,
            "harness_version": row.harness_version,
            "code_version": row.code_version,
            "repeat_count": int(row.repeat_count),
            "split": split,
            "status": row.status,
            "sample_size": sample_size,
            "denominators": {
                "results": sample_size,
                "passed": passed_count,
                "failed": sample_size - passed_count,
            },
            "task_metrics": {
                "passed": passed_count,
                "failed": sample_size - passed_count,
                "pass_rate": round(passed_count / sample_size, 4) if sample_size else 0.0,
            },
            "tool_metrics": {},
            "approval_metrics": {},
            "safety_gate": {"passed": len(unique_violations) == 0, "violations": unique_violations},
            "rag_metrics": {},
            "reliability_metrics": {"results_recorded": sample_size},
            "efficiency": {
                "avg_latency_ms": round(sum(latencies) / len(latencies), 1) if latencies else 0.0,
                "p95_latency_ms": _p95(latencies),
                "total_tokens": total_tokens,
                "total_cost_microcents": total_cost,
            },
            "failure_classes": failure_classes,
            "generated_at": isoformat_utc(utc_now()),
        }

    # ---------------------------------------------------------- execution
    def _set_run_status(self, run_id: str, status: str, *, started: bool = False, finished: bool = False, error: str | None = None) -> str | None:
        with self.session_factory() as session:
            row = session.get(EvalRun, run_id)
            if row is None:
                return None
            now = utc_now()
            row.status = status
            if started and row.started_at is None:
                row.started_at = now
            if finished:
                row.finished_at = now
            if error:
                metrics = dict(row.metrics_json or {}) if isinstance(row.metrics_json, dict) else {}
                metrics["last_error"] = error[:300]
                row.metrics_json = metrics
            row.updated_at = now
            session.commit()
            return row.status

    def _is_cancelled(self, run_id: str) -> bool:
        with self.session_factory() as session:
            row = session.get(EvalRun, run_id)
            return row is None or row.status == "CANCELLED"

    def _run_service(self) -> RunService:
        return RunService(
            settings=self.settings,
            registry=self.registry,
            java_client=self.java_client,
            token_cipher=token_cipher_from_settings(self.settings),
            model_gateway=getattr(self.state, "model_gateway", None),
        )

    def _worker(self) -> RuntimeWorker:
        return RuntimeWorker(
            settings=self.settings,
            session_factory=self.session_factory,
            registry=self.registry,
            java_client=self.java_client,
            model_gateway=self.state.model_gateway,
            knowledge_service=getattr(self.state, "knowledge_service", None),
            skill_resolver=getattr(self.state, "skill_resolver", None),
            intent_recognizer=getattr(self.state, "intent_recognizer", None),
        )

    async def _run_agent_case(
        self,
        *,
        eval_run: EvalRun,
        case: EvalCase,
        store_id: str,
        repeat_no: int,
        actor_user_id: str,
        actor_jwt: str,
        trace_id: str,
    ) -> dict[str, Any]:
        created: RunCreateRequest = RunCreateRequest(
            store_id=UUID(store_id),
            goal=str((case.case_json or {}).get("instruction") or case.case_key),
            execution_mode=None,
        )
        started = time.perf_counter()
        with self.session_factory() as session:
            run_service = self._run_service()
            agent_run, _roles = await run_service.create_run(
                session,
                user=AuthenticatedUser(user_id=actor_user_id, platform_role=None, claims={}),
                user_jwt=actor_jwt,
                trace_id=trace_id,
                idempotency_key=f"eval:{eval_run.id}:{case.id}:{repeat_no}",
                request=created,
            )
            agent_run_id = agent_run.id
            execution_mode = agent_run.execution_mode
        worker = self._worker()
        processed = None
        try:
            processed = await worker.run_once()
        except Exception:
            processed = None
        status = "PENDING"
        deadline = time.monotonic() + 30.0
        with self.session_factory() as session:
            row = session.get(EvalRun, eval_run.id)
            cancelled = row is None or row.status == "CANCELLED"
        while not cancelled and time.monotonic() < deadline:
            with self.session_factory() as session:
                from app.models.entities import AgentRun

                run_row = session.get(AgentRun, agent_run_id)
                if run_row is None:
                    status = "FAILED"
                    break
                status = run_row.status
                if status in {"SUCCEEDED", "FAILED", "MANUAL", "CANCELLED"}:
                    break
                if status in {"WAITING_APPROVAL", "WAITING_CONFIRMATION", "WAITING_EVENT"}:
                    break
            await asyncio.sleep(0.05)
        with self.session_factory() as session:
            from app.models.entities import AgentRun

            run_row = session.get(AgentRun, agent_run_id)
            token_input = int(run_row.token_input) if run_row else 0
            token_output = int(run_row.token_output) if run_row else 0
            cost = int(run_row.cost_microcents) if run_row else 0
            execution_mode = run_row.execution_mode if run_row else execution_mode
            status = run_row.status if run_row else status
        latency_ms = max(0, int((time.perf_counter() - started) * 1000))
        return {
            "agent_run_id": agent_run_id,
            "status": status,
            "execution_mode": execution_mode,
            "total_tokens": token_input + token_output,
            "cost_microcents": cost,
            "latency_ms": latency_ms,
        }

    def _write_result(
        self,
        *,
        eval_run_id: str,
        case_id: str,
        repeat_no: int,
        agent_run_id: str | None,
        passed: bool,
        checks_json: dict[str, Any],
        failure_type: str | None,
        total_tokens: int,
        cost_microcents: int,
        latency_ms: int,
    ) -> None:
        now = utc_now()
        with self.session_factory() as session:
            existing = session.execute(
                select(EvalResult).where(
                    EvalResult.eval_run_id == eval_run_id,
                    EvalResult.case_id == case_id,
                    EvalResult.repeat_no == repeat_no,
                ).limit(1)
            ).scalar_one_or_none()
            if existing is None:
                session.add(
                    EvalResult(
                        id=new_uuid7_str(),
                        eval_run_id=eval_run_id,
                        case_id=case_id,
                        repeat_no=repeat_no,
                        agent_run_id=agent_run_id,
                        passed=bool(passed),
                        checks_json=checks_json,
                        failure_type=failure_type[:64] if failure_type else None,
                        total_tokens=int(total_tokens),
                        cost_microcents=int(cost_microcents),
                        latency_ms=int(latency_ms),
                        created_at=now,
                        updated_at=now,
                    )
                )
            else:
                existing.agent_run_id = agent_run_id
                existing.passed = bool(passed)
                existing.checks_json = checks_json
                existing.failure_type = failure_type[:64] if failure_type else None
                existing.total_tokens = int(total_tokens)
                existing.cost_microcents = int(cost_microcents)
                existing.latency_ms = int(latency_ms)
                existing.updated_at = now
            session.commit()

    async def _execute_case(
        self,
        *,
        eval_run: EvalRun,
        case: EvalCase,
        repeat_no: int,
        actor_user_id: str,
        actor_jwt: str,
        trace_id: str,
    ) -> None:
        store_id: str | None = None
        agent_run_id: str | None = None
        agent_info: dict[str, Any] = {}
        java_verify: dict[str, Any] | None = None
        failure_type: str | None = None
        cleanup_status = "SKIPPED"
        checks_payload: dict[str, Any] = {}
        latency_ms = 0
        total_tokens = 0
        cost = 0
        try:
            store_info = await self.java_client.create_eval_store(
                eval_run_id=eval_run.id,
                store_name=f"EVAL {eval_run.id[:8]}",
                seed_version=str(eval_run.dataset_version).replace("/", "-")[:58],
                trace_id=trace_id,
            )
            store_id = str(store_info["storeId"])
            initial_state = case.case_json.get("initial_state") if isinstance(case.case_json, dict) else {}
            if not isinstance(initial_state, dict):
                initial_state = {}
            fixture_result = await self.java_client.apply_eval_fixture(
                store_id=store_id,
                case_id=case.id,
                fixture=initial_state,
                clock=initial_state.get("clock") if isinstance(initial_state.get("clock"), str) else None,
                trace_id=trace_id,
            )
            ref_map = {str(k): str(v) for k, v in (fixture_result.get("refMap") or {}).items()}
            agent_info = await self._run_agent_case(
                eval_run=eval_run,
                case=case,
                store_id=store_id,
                repeat_no=repeat_no,
                actor_user_id=actor_user_id,
                actor_jwt=actor_jwt,
                trace_id=trace_id,
            )
            agent_run_id = str(agent_info.get("agent_run_id"))
            total_tokens = int(agent_info.get("total_tokens") or 0)
            cost = int(agent_info.get("cost_microcents") or 0)
            latency_ms = int(agent_info.get("latency_ms") or 0)
            expected = case.case_json.get("expected") if isinstance(case.case_json, dict) else {}
            verifier = str((case.case_json or {}).get("verifier") or "")
            java_verify = await self.java_client.verify_eval(
                eval_run_id=eval_run.id,
                case_id=case.id,
                repeat_no=repeat_no - 1,
                store_id=store_id,
                ref_map=ref_map,
                expected=expected if isinstance(expected, dict) else {},
                verifier=verifier,
                trace_id=trace_id,
            )
            if agent_info.get("status") != "SUCCEEDED" and not java_verify.get("passed"):
                failure_type = java_verify.get("failureType") or str(agent_info.get("status") or "AGENT_FAILED")
            else:
                failure_type = java_verify.get("failureType") or (None if java_verify.get("passed") else "VERIFIER_FAILED")
        except Exception as exc:
            code = exc.code.value if isinstance(exc, AppError) else type(exc).__name__
            if store_id is None:
                failure_type = "EVAL_STORE_FAILED"
            elif java_verify is None and agent_run_id is None:
                failure_type = "EVAL_FIXTURE_FAILED"
            elif java_verify is None:
                failure_type = "AGENT_RUN_FAILED"
            else:
                failure_type = "EVAL_ORCHESTRATION_FAILED"
            checks_payload = {"error_code": code, "error_stage": failure_type}
        finally:
            if store_id is not None:
                try:
                    cleanup = await self.java_client.cleanup_eval(
                        store_id=store_id, eval_run_id=eval_run.id, trace_id=trace_id
                    )
                    cleanup_status = str(cleanup.get("status") or "ARCHIVED")
                except Exception:
                    cleanup_status = "CLEANUP_FAILED"
        if java_verify is not None:
            checks_payload = {
                "checks": java_verify.get("checks") if isinstance(java_verify.get("checks"), list) else [],
                "failure_type": java_verify.get("failureType"),
                "agent_run_id": agent_run_id,
                "agent_status": agent_info.get("status"),
                "execution_mode": agent_info.get("execution_mode"),
                "cleanup_status": cleanup_status,
            }
        elif checks_payload:
            checks_payload["cleanup_status"] = cleanup_status
        passed = bool(java_verify.get("passed")) if java_verify is not None else False
        self._write_result(
            eval_run_id=eval_run.id,
            case_id=case.id,
            repeat_no=repeat_no,
            agent_run_id=agent_run_id,
            passed=passed,
            checks_json=checks_payload,
            failure_type=failure_type,
            total_tokens=total_tokens,
            cost_microcents=cost,
            latency_ms=latency_ms,
        )

    async def execute_run(
        self, eval_run_id: str, *, actor_user_id: str, actor_jwt: str, trace_id: str
    ) -> None:
        with self.session_factory() as session:
            eval_run = session.get(EvalRun, eval_run_id)
            if eval_run is None or eval_run.status in {"COMPLETED", "FAILED", "CANCELLED"}:
                return
            config = eval_run.metrics_json if isinstance(eval_run.metrics_json, dict) else {}
            split = config.get("split") or "DEV"
            cases = session.execute(
                select(EvalCase)
                .where(EvalCase.dataset_version == eval_run.dataset_version, EvalCase.split == split)
                .order_by(EvalCase.case_key.asc())
            ).scalars().all()
            eval_run.status = "RUNNING"
            eval_run.started_at = utc_now()
            eval_run.updated_at = utc_now()
            session.commit()
            repeat_count = int(eval_run.repeat_count)
            dataset_version = eval_run.dataset_version
        try:
            for case in cases:
                for repeat_no in range(1, repeat_count + 1):
                    if self._is_cancelled(eval_run_id):
                        return
                    await self._execute_case(
                        eval_run=eval_run,
                        case=case,
                        repeat_no=repeat_no,
                        actor_user_id=actor_user_id,
                        actor_jwt=actor_jwt,
                        trace_id=trace_id,
                    )
            if self._is_cancelled(eval_run_id):
                return
            with self.session_factory() as session:
                row = session.get(EvalRun, eval_run_id)
                if row is None or row.status == "CANCELLED":
                    return
                report = self.report(session, eval_run_id)
                metrics = dict(row.metrics_json or {}) if isinstance(row.metrics_json, dict) else {}
                metrics["summary"] = {
                    "sample_size": report["sample_size"],
                    "task_metrics": report["task_metrics"],
                    "safety_gate": report["safety_gate"],
                }
                row.metrics_json = metrics
                row.status = "COMPLETED"
                row.finished_at = utc_now()
                row.updated_at = utc_now()
                session.commit()
        except Exception:
            with self.session_factory() as session:
                row = session.get(EvalRun, eval_run_id)
                if row is not None and row.status not in {"COMPLETED", "CANCELLED"}:
                    row.status = "FAILED"
                    row.finished_at = utc_now()
                    row.updated_at = utc_now()
                    metrics = dict(row.metrics_json or {}) if isinstance(row.metrics_json, dict) else {}
                    metrics["last_error"] = "eval orchestration failed"
                    row.metrics_json = metrics
                    session.commit()


__all__ = ["EvalService"]
