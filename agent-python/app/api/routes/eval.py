"""T30 evaluation orchestration APIs (specs/openapi/agent-python.json)."""
from __future__ import annotations

from typing import Literal
from uuid import UUID

from fastapi import APIRouter, BackgroundTasks, Depends, Header, Path, Query, Request
from sqlalchemy.orm import Session

from app.api.deps import bearer_token_from_request, get_current_user, get_db_session
from app.core.auth import AuthenticatedUser
from app.core.errors import AppError, ErrorCode
from app.eval.service import EvalService, _case_dict, _result_dict, _run_dict
from app.schemas.envelope import success_response
from app.schemas.eval import EvalCaseImportRequest, EvalRunCreateRequest

router = APIRouter(prefix="/api/agent/eval", tags=["eval"])


def _require_admin(user: AuthenticatedUser) -> None:
    if (user.platform_role or "").upper() != "PLATFORM_ADMIN":
        raise AppError(
            ErrorCode.FORBIDDEN,
            "platform administrator role is required for evaluation APIs",
            stage="eval_authz",
        )


def _trace_id(request: Request) -> str:
    return str(getattr(request.state, "trace_id", "") or "")


@router.get("/cases")
async def list_eval_cases(
    request: Request,
    dataset_version: str | None = Query(default=None),
    category: Literal["PRODUCT", "INVENTORY", "ADS", "SUPPORT", "ANOMALY", "MARKETING"] | None = Query(default=None),
    split: Literal["DEV", "HOLDOUT"] | None = Query(default=None),
    execution_mode: Literal["SINGLE", "MULTI"] | None = Query(default=None),
    page: int = Query(default=1, ge=1),
    page_size: int = Query(default=20, ge=1, le=100),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
):
    _require_admin(user)
    service = EvalService(request.app.state)
    data = service.list_cases(
        session,
        dataset_version=dataset_version,
        category=category,
        split=split,
        execution_mode=execution_mode,
        page=page,
        page_size=page_size,
    )
    return success_response(request, data)


@router.post("/cases")
async def import_eval_cases(
    request: Request,
    body: EvalCaseImportRequest,
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    _require_admin(user)
    service = EvalService(request.app.state)
    data = service.import_cases(session, body, actor_id=user.user_id)
    return success_response(request, data, status_code=201)


@router.post("/runs")
async def create_eval_run(
    request: Request,
    body: EvalRunCreateRequest,
    background_tasks: BackgroundTasks,
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    _require_admin(user)
    service = EvalService(request.app.state)
    row = service.create_run(session, body, idempotency_key=idempotency_key, actor_id=user.user_id)
    response = success_response(request, _run_dict(row), status_code=202)
    if row.status == "PENDING":
        actor_jwt = bearer_token_from_request(request)
        background_tasks.add_task(
            service.execute_run,
            row.id,
            actor_user_id=user.user_id,
            actor_jwt=actor_jwt,
            trace_id=_trace_id(request),
        )
    return response


@router.get("/runs")
async def list_eval_runs(
    request: Request,
    dataset_version: str | None = Query(default=None),
    status: Literal["PENDING", "RUNNING", "COMPLETED", "FAILED", "CANCELLED"] | None = Query(default=None),
    page: int = Query(default=1, ge=1),
    page_size: int = Query(default=20, ge=1, le=100),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
):
    _require_admin(user)
    service = EvalService(request.app.state)
    data = service.list_runs(session, dataset_version=dataset_version, status=status, page=page, page_size=page_size)
    return success_response(request, data)


@router.get("/runs/{id}")
async def get_eval_run(
    request: Request,
    id: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
):
    _require_admin(user)
    service = EvalService(request.app.state)
    row = service.get_run(session, str(id))
    return success_response(request, _run_dict(row))


@router.get("/runs/{id}/results")
async def list_eval_results(
    request: Request,
    id: UUID = Path(...),
    page: int = Query(default=1, ge=1),
    page_size: int = Query(default=20, ge=1, le=100),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
):
    _require_admin(user)
    service = EvalService(request.app.state)
    data = service.list_results(session, str(id), page=page, page_size=page_size)
    return success_response(request, data)


@router.get("/runs/{id}/report")
async def get_eval_report(
    request: Request,
    id: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
):
    _require_admin(user)
    service = EvalService(request.app.state)
    report = service.report(session, str(id))
    return success_response(request, report)


@router.post("/runs/{id}/cancel")
async def cancel_eval_run(
    request: Request,
    id: UUID = Path(...),
    user: AuthenticatedUser = Depends(get_current_user),
    session: Session = Depends(get_db_session),
    idempotency_key: str = Header(..., alias="Idempotency-Key", min_length=8, max_length=128),
):
    _require_admin(user)
    service = EvalService(request.app.state)
    row = service.cancel_run(session, str(id))
    return success_response(request, _run_dict(row))
