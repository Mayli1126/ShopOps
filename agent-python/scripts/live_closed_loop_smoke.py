#!/usr/bin/env python3
"""Live four-chain closed-loop smoke against real Java, real Python worker, real model and local RAG.

Secrets are read only from local environment/docker container environment and never printed.
Temporary resources use a unique temp store/users and are cleaned up afterwards; DEMO stores are
only snapshotted read-only to verify they were not modified.

Usage:
  .venv/Scripts/python.exe scripts/live_closed_loop_smoke.py
  .venv/Scripts/python.exe scripts/live_closed_loop_smoke.py --only product
  .venv/Scripts/python.exe scripts/live_closed_loop_smoke.py --keep   # debug only: leave temp data
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import subprocess
import sys
import time
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

import httpx

ROOT = Path(__file__).resolve().parents[2]
AGENT_DIR = Path(__file__).resolve().parents[1]
DEFAULT_JAVA_URL = "http://127.0.0.1:8080"
DEFAULT_AGENT_URL = "http://127.0.0.1:8000"
MYSQL_CONTAINER = "shopops-mysql-1"
TERMINAL_RUN_STATES = {"SUCCEEDED", "MANUAL", "FAILED", "CANCELLED"}


class SmokeError(RuntimeError):
    pass


def _load_dotenv(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    if not path.is_file():
        return values
    for raw in path.read_text(encoding="utf-8", errors="ignore").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        values[key.strip()] = value.strip().strip('"').strip("'")
    return values


def _masked_model_config() -> dict[str, Any]:
    dotenv = _load_dotenv(ROOT / ".env")
    def pick(key: str) -> str | None:
        value = os.environ.get(key) or dotenv.get(key)
        return value.strip() if value and value.strip() else None
    return {
        "provider": pick("MODEL_PROVIDER") or "unknown",
        "primary_model": pick("MODEL_NAME") or "unknown",
        "fallback_model": pick("FALLBACK_MODEL_NAME"),
    }


def _uuid() -> str:
    return str(uuid.uuid4())


def _idem(prefix: str = "smoke") -> str:
    return f"{prefix}-{uuid.uuid4()}"


def _sql_lit(value: Any) -> str:
    text = str(value)
    return "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'"


class MySql:
    """Root SQL helper through the MySQL container's own env (no secret ever printed)."""

    def __init__(self, container: str = MYSQL_CONTAINER) -> None:
        self.container = container

    def _run(self, db: str, sql: str) -> str:
        script = (
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot --default-character-set=utf8mb4 '
            f"-N -B -r {db}"
        )
        proc = subprocess.run(
            ["docker", "exec", "-i", self.container, "sh", "-c", script],
            input=sql.encode("utf-8"),
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            timeout=120,
        )
        if proc.returncode != 0:
            safe = proc.stderr.decode("utf-8", errors="replace").replace("\n", " ")[:240]
            raise SmokeError(f"mysql command failed (db={db}, rc={proc.returncode}): {safe}")
        return proc.stdout.decode("utf-8", errors="replace")

    def query(self, db: str, sql: str) -> list[list[str]]:
        raw = self._run(db, sql)
        rows: list[list[str]] = []
        for line in raw.splitlines():
            if not line:
                continue
            rows.append(line.split("\t"))
        return rows

    def exec(self, db: str, sql: str) -> None:
        self._run(db, sql)

    def tables_with(self, db: str, column: str) -> list[str]:
        rows = self.query(
            db,
            "SELECT table_name FROM information_schema.columns "
            f"WHERE table_schema={_sql_lit(db)} AND column_name={_sql_lit(column)} "
            "ORDER BY table_name;",
        )
        return [row[0] for row in rows if row and row[0]]


class Api:
    def __init__(self, base_url: str, *, timeout: float = 60.0) -> None:
        self.base_url = base_url.rstrip("/")
        self.client = httpx.Client(timeout=timeout)

    def close(self) -> None:
        self.client.close()

    def request(
        self,
        method: str,
        path: str,
        *,
        token: str | None = None,
        store_id: str | None = None,
        body: Any = None,
        idempotency_key: str | None = None,
        headers: dict[str, str] | None = None,
        client_ip: str | None = None,
        timeout: float | None = None,
        allow_error: bool = False,
    ) -> tuple[int, dict[str, Any]]:
        merged: dict[str, str] = {"Accept": "application/json"}
        if token:
            merged["Authorization"] = f"Bearer {token}"
        if store_id:
            merged["X-Store-Id"] = store_id
        if idempotency_key:
            merged["Idempotency-Key"] = idempotency_key
        if client_ip:
            merged["X-Forwarded-For"] = client_ip
        if headers:
            merged.update(headers)
        try:
            response = self.client.request(
                method,
                self.base_url + path,
                json=body,
                headers=merged,
                timeout=timeout or self.client.timeout,
            )
        except httpx.HTTPError as exc:
            raise SmokeError(f"{method} {path} network error: {type(exc).__name__}") from None
        try:
            payload = response.json()
        except ValueError:
            payload = {"raw_length": len(response.content)}
        if response.status_code >= 400 and not allow_error:
            code = payload.get("code") if isinstance(payload, dict) else None
            message = payload.get("message") if isinstance(payload, dict) else None
            raise SmokeError(
                f"{method} {path} HTTP {response.status_code} code={code} message={str(message)[:240]}"
            )
        return response.status_code, payload


@dataclass
class User:
    key: str
    username: str
    password: str
    user_id: str
    token: str


@dataclass
class Context:
    java: Api
    agent: Api
    db: MySql
    state: dict[str, Any] = field(default_factory=dict)
    report: dict[str, Any] = field(default_factory=dict)

    def user(self, key: str) -> User:
        return self.state["users"][key]


def _register_login(ctx: Context, key: str) -> User:
    suffix = uuid.uuid4().hex[:10]
    username = f"smoke_{key}_{suffix}"
    password = f"Smoke!{uuid.uuid4().hex[:16]}aA1"
    ip = f"203.0.113.{100 + (int(uuid.uuid4().int) % 100)}"
    status, payload = ctx.java.request(
        "POST", "/api/auth/register",
        body={"username": username, "password": password, "nickname": f"smoke {key}"},
        client_ip=ip,
    )
    if status not in (200, 201):
        raise SmokeError(f"register {key} failed: HTTP {status}")
    me = payload.get("data") or {}
    user_id = str((me.get("user") or {}).get("id") or "")
    if not user_id:
        raise SmokeError(f"register {key} response missing user id")
    status, payload = ctx.java.request(
        "POST", "/api/auth/login",
        body={"username": username, "password": password},
        client_ip=ip,
    )
    token = (payload.get("data") or {}).get("access_token") or (payload.get("data") or {}).get("accessToken")
    if status != 200 or not token:
        raise SmokeError(f"login {key} failed: HTTP {status}")
    return User(key=key, username=username, password=password, user_id=user_id, token=str(token))


def _setup(ctx: Context) -> None:
    admin = _register_login(ctx, "admin")
    approver = _register_login(ctx, "approver")
    buyer = _register_login(ctx, "buyer")
    ctx.state["users"] = {"admin": admin, "approver": approver, "buyer": buyer}
    ctx.state["user_ids"] = [admin.user_id, approver.user_id, buyer.user_id]
    status, payload = ctx.java.request(
        "POST", "/api/stores",
        token=admin.token,
        idempotency_key=_idem("store"),
        body={"name": f"LiveSmoke-{uuid.uuid4().hex[:8]}", "timezone": "Asia/Shanghai"},
    )
    store = payload.get("data") or {}
    store_id = str(store.get("id") or "")
    if status not in (200, 201) or not store_id:
        raise SmokeError("temp store creation failed")
    ctx.state["store_id"] = store_id
    ctx.java.request(
        "POST", f"/api/stores/{store_id}/members",
        token=admin.token,
        idempotency_key=_idem("member"),
        body={"user_id": approver.user_id, "role": "APPROVER"},
    )
    status, payload = ctx.java.request("GET", "/api/mall/categories")
    items = ((payload.get("data") or {}).get("items") or [])
    category_id = None
    for item in items:
        if isinstance(item, dict) and item.get("status", "ACTIVE") == "ACTIVE" and item.get("id"):
            category_id = str(item["id"])
            break
    if not category_id:
        raise SmokeError("no active category available for product fixture")
    ctx.state["category_id"] = category_id
    ctx.report["temp"] = {
        "store_id": store_id,
        "user_ids": ctx.state["user_ids"],
        "model_config": _masked_model_config(),
    }
    print("[setup] temp store/users created", flush=True)


def _agent_run(ctx: Context, user: User, goal: str) -> str:
    store_id = ctx.state["store_id"]
    status, payload = ctx.agent.request(
        "POST", "/api/agent/runs",
        token=user.token,
        idempotency_key=_idem("run"),
        body={"store_id": store_id, "goal": goal},
        timeout=120.0,
    )
    if status not in (200, 202):
        raise SmokeError(f"create run failed HTTP {status}")
    data = payload.get("data") or {}
    run_id = str(data.get("run_id") or "")
    if not run_id:
        raise SmokeError("create run response missing run_id")
    return run_id


def _run_detail(ctx: Context, token: str, run_id: str) -> dict[str, Any]:
    _, payload = ctx.agent.request(
        "GET", f"/api/agent/runs/{run_id}",
        token=token,
        timeout=30.0,
    )
    return payload.get("data") or {}


def _wait_run(
    ctx: Context,
    token: str,
    run_id: str,
    *,
    until: set[str] | None = None,
    timeout: float = 240.0,
) -> dict[str, Any]:
    expected_wait_or_terminal = until or {
        "WAITING_APPROVAL", "WAITING_CONFIRMATION", "WAITING_EVENT",
        "SUCCEEDED", "MANUAL", "FAILED", "CANCELLED",
    }
    deadline = time.monotonic() + timeout
    last_status = None
    while time.monotonic() < deadline:
        detail = _run_detail(ctx, token, run_id)
        status = str(detail.get("status") or "")
        if status != last_status:
            print(f"[run] {run_id[:8]} -> {status}", flush=True)
            last_status = status
        if status in expected_wait_or_terminal:
            return detail
        time.sleep(1.5)
    raise SmokeError(f"run {run_id} timeout; last status={last_status}")


def _latest_approval(detail: dict[str, Any], *, mode: str | None = None, action_type: str | None = None) -> dict[str, Any]:
    approvals = detail.get("approvals") if isinstance(detail.get("approvals"), list) else []
    for item in reversed(approvals):
        if not isinstance(item, dict):
            continue
        if mode and item.get("approval_mode") != mode:
            continue
        if action_type and item.get("action_type") != action_type:
            continue
        if item.get("approval_id"):
            return item
    raise SmokeError(f"run {detail.get('run_id')} missing expected approval mode={mode} action={action_type}: {approvals}")


def _approval_get(ctx: Context, token: str, approval_id: str) -> dict[str, Any]:
    _, payload = ctx.java.request(
        "GET", f"/api/ops/approvals/{approval_id}",
        token=token,
        store_id=ctx.state["store_id"],
    )
    return payload.get("data") or {}


def _decide(ctx: Context, user: User, approval_id: str, action: str, *, idempotency_key: str | None = None) -> dict[str, Any]:
    idem = idempotency_key or _idem(f"decision-{action}")
    _, payload = ctx.java.request(
        "POST", f"/api/ops/approvals/{approval_id}/{action}",
        token=user.token,
        store_id=ctx.state["store_id"],
        idempotency_key=idem,
        body={"comment": f"live smoke {action}"},
        timeout=60.0,
    )
    data = payload.get("data") or {}
    if data.get("approval_id") and data.get("approval_id") != approval_id:
        raise SmokeError("approval decision returned mismatched approval id")
    return data


def _tool_call_names(ctx: Context, run_id: str) -> list[str]:
    rows = ctx.db.query(
        "shopops_agent",
        f"SELECT tool_name FROM agent_tool_calls WHERE run_id={_sql_lit(run_id)} ORDER BY created_at, id;",
    )
    return [row[0] for row in rows if row]


def _model_calls_summary(ctx: Context, run_id: str) -> dict[str, Any]:
    rows = ctx.db.query(
        "shopops_agent",
        "SELECT model, purpose, status, input_tokens, output_tokens, cost_microcents "
        f"FROM agent_model_calls WHERE run_id={_sql_lit(run_id)} ORDER BY created_at, id;",
    )
    models: set[str] = set()
    purposes: list[str] = []
    input_tokens = 0
    output_tokens = 0
    cost = 0
    for row in rows:
        if len(row) < 6:
            continue
        models.add(row[0])
        purposes.append(row[1])
        input_tokens += int(row[3] or 0)
        output_tokens += int(row[4] or 0)
        cost += int(row[5] or 0)
    return {
        "models": sorted(models),
        "purposes": purposes,
        "input_tokens": input_tokens,
        "output_tokens": output_tokens,
        "cost_microcents": cost,
    }


def _record_run(ctx: Context, chain: dict[str, Any], label: str, run_id: str, detail: dict[str, Any], *, started: float | None = None) -> None:
    calls = _model_calls_summary(ctx, run_id)
    entry = {
        "step": label,
        "run_id": run_id,
        "status": detail.get("status"),
        "outcome": (detail.get("result_summary") or {}).get("outcome"),
        "content": str((detail.get("result_summary") or {}).get("content") or "")[:400],
        "cost_microcents": int(detail.get("cost_microcents") or 0),
        "token_input": int(detail.get("token_input") or 0),
        "token_output": int(detail.get("token_output") or 0),
        "model_calls": calls,
        "elapsed_seconds": round(time.monotonic() - started, 2) if started is not None else None,
        "tools": _tool_call_names(ctx, run_id),
    }
    chain.setdefault("steps", []).append(entry)
    unique_costs = {
        step["run_id"]: int(step["cost_microcents"] or 0)
        for step in chain["steps"]
        if isinstance(step, dict) and step.get("run_id")
    }
    chain["cost_microcents"] = sum(unique_costs.values())


def _seed_product_direct(ctx: Context) -> dict[str, str]:
    if ctx.state.get("product_id") and ctx.state.get("sku_id"):
        return {"product_id": ctx.state["product_id"], "sku_id": ctx.state["sku_id"]}
    admin = ctx.user("admin")
    store_id = ctx.state["store_id"]
    suffix = uuid.uuid4().hex[:8]
    spu = f"SPU-SMOKE-{suffix}"
    body = {
        "spu_code": spu,
        "category_id": ctx.state["category_id"],
        "title": f"LiveSmoke商品{suffix}",
        "brand": "LiveSmoke",
        "description": "优质商品描述，适合日常使用。",
        "selling_points": ["卖点一", "卖点二"],
        "images": ["https://example.com/img/smoke.jpg"],
        "skus": [
            {
                "sku_code": f"{spu}-S1",
                "spec": {"color": "black"},
                "price_cents": 1999,
                "cost_cents": 800,
                "active": True,
            }
        ],
    }
    _, payload = ctx.java.request(
        "POST", "/api/ops/products",
        token=admin.token,
        store_id=store_id,
        body=body,
    )
    data = payload.get("data") or {}
    product_id = str(data.get("id") or "")
    skus = data.get("skus") or []
    sku_id = str((skus[0] or {}).get("id") or "") if skus else ""
    if not product_id or not sku_id:
        raise SmokeError("direct product fixture creation failed")
    ctx.db.exec(
        "shopops",
        f"UPDATE products SET status='ONLINE', compliance_status='PASS', updated_at=NOW(3) "
        f"WHERE id={_sql_lit(product_id)} AND store_id={_sql_lit(store_id)};",
    )
    ctx.state["product_id"] = product_id
    ctx.state["sku_id"] = sku_id
    ctx.state["spu_code"] = spu
    return {"product_id": product_id, "sku_id": sku_id}


def _seed_order(ctx: Context) -> dict[str, str]:
    if ctx.state.get("order_id"):
        return {
            "order_id": ctx.state["order_id"],
            "product_id": ctx.state["product_id"],
            "sku_id": ctx.state["sku_id"],
        }
    admin = ctx.user("admin")
    buyer = ctx.user("buyer")
    store_id = ctx.state["store_id"]
    product_id = ctx.state["product_id"]
    sku_id = ctx.state["sku_id"]
    order_id = _uuid()
    item_id = _uuid()
    now = datetime.now(timezone.utc)
    created = now - timedelta(days=1)
    paid = created + timedelta(minutes=5)
    shipped = now - timedelta(hours=6)
    def ts(value: datetime) -> str:
        return value.strftime("%Y-%m-%d %H:%M:%S")
    sql = f"""
INSERT INTO orders (id, store_id, user_id, order_source, status, risk_level,
  total_item_cents, discount_cents, freight_cents, payable_cents, refunded_cents,
  coupon_discount_cents, shipping_address_json, payment_deadline_at, paid_at, shipped_at,
  delivered_at, completed_at, cancelled_at, version, created_at, updated_at)
VALUES ({_sql_lit(order_id)}, {_sql_lit(store_id)}, {_sql_lit(buyer.user_id)}, 'NORMAL', 'SHIPPED', 'NONE',
  1999, 0, 0, 1999, 0, 0, '{{"province":"测试","city":"测试","detail":"测试地址"}}',
  {_sql_lit(ts(created + timedelta(hours=1)))}, {_sql_lit(ts(paid))}, {_sql_lit(ts(shipped))},
  NULL, NULL, NULL, 0, {_sql_lit(ts(created))}, {_sql_lit(ts(shipped))});
INSERT INTO order_items (id, order_id, store_id, product_id, sku_id, title_snapshot,
  spec_snapshot_json, unit_price_cents, quantity, line_amount_cents, discount_share_cents,
  paid_amount_cents, created_at, updated_at)
VALUES ({_sql_lit(item_id)}, {_sql_lit(order_id)}, {_sql_lit(store_id)}, {_sql_lit(product_id)},
  {_sql_lit(sku_id)}, 'LiveSmoke商品', NULL, 1999, 1, 1999, 0, 1999,
  {_sql_lit(ts(created))}, {_sql_lit(ts(shipped))});
INSERT INTO logistics (id, store_id, order_id, shipment_type, tracking_no, carrier, status,
  shipped_at, version, created_at, updated_at)
VALUES ({_sql_lit(_uuid())}, {_sql_lit(store_id)}, {_sql_lit(order_id)}, 'ORIGINAL',
  {_sql_lit('LIVE' + uuid.uuid4().hex[:12].upper())}, 'SF', 'IN_TRANSIT',
  {_sql_lit(ts(shipped))}, 0, {_sql_lit(ts(shipped))}, {_sql_lit(ts(shipped))});
INSERT INTO payments (id, order_id, store_id, user_id, amount_cents, attempt_no, status, channel,
  created_at, updated_at)
VALUES ({_sql_lit(_uuid())}, {_sql_lit(order_id)}, {_sql_lit(store_id)}, {_sql_lit(buyer.user_id)},
  1999, 1, 'SUCCEEDED', 'MOCK', {_sql_lit(ts(paid))}, {_sql_lit(ts(paid))});
"""
    ctx.db.exec("shopops", sql)
    ctx.state["order_id"] = order_id
    return {"order_id": order_id, "product_id": product_id, "sku_id": sku_id}


def chain_product(ctx: Context) -> dict[str, Any]:
    chain: dict[str, Any] = {"name": "product", "status": "RUNNING", "steps": [], "cost_microcents": 0}
    ctx.report.setdefault("chains", {})["product"] = chain
    admin = ctx.user("admin")
    approver = ctx.user("approver")
    store_id = ctx.state["store_id"]
    spu = f"SPU-LIVE-{uuid.uuid4().hex[:8]}"
    payload = {
        "spu_code": spu,
        "category_id": ctx.state["category_id"],
        "title": "LiveSmoke保温杯",
        "brand": "LiveSmoke",
        "description": "优质商品描述，适合日常使用。",
        "selling_points": ["卖点一", "卖点二"],
        "images": ["https://example.com/img/smoke.jpg"],
        "skus": [
            {
                "sku_code": f"{spu}-S1",
                "spec": {"color": "blue", "size": "500ml"},
                "price_cents": 1999,
                "cost_cents": 800,
            }
        ],
    }
    goal = "商品工作流：创建商品草稿 " + json.dumps(payload, ensure_ascii=False)
    started = time.monotonic()
    run_id = _agent_run(ctx, admin, goal)
    detail = _wait_run(ctx, admin.token, run_id)
    if detail.get("status") != "WAITING_CONFIRMATION":
        _record_run(ctx, chain, "create_draft_proposal", run_id, detail, started=started)
        raise SmokeError(f"product draft expected WAITING_CONFIRMATION, got {detail.get('status')}: {detail.get('result_summary')}")
    approval = _latest_approval(detail, mode="CONFIRMATION", action_type="CREATE_PRODUCT_DRAFT")
    approval_id = approval["approval_id"]
    chain["draft_approval_id"] = approval_id
    before_count = int(ctx.db.query(
        "shopops",
        f"SELECT COUNT(*) FROM products WHERE store_id={_sql_lit(store_id)} AND spu_code={_sql_lit(spu)};",
    )[0][0] or 0)
    if before_count != 0:
        raise SmokeError("product draft was created before confirmation")
    approval_before = _approval_get(ctx, admin.token, approval_id)
    if approval_before.get("status") != "PENDING":
        raise SmokeError(f"draft approval expected PENDING before confirm, got {approval_before.get('status')}")
    decision = _decide(ctx, admin, approval_id, "confirm")
    _record_run(ctx, chain, "create_draft_proposal", run_id, detail, started=started)
    resume_started = time.monotonic()
    resumed = _wait_run(ctx, admin.token, run_id, until=TERMINAL_RUN_STATES)
    _record_run(ctx, chain, "create_draft_resume_verify", run_id, resumed, started=resume_started)
    outcome = (resumed.get("result_summary") or {}).get("outcome")
    if resumed.get("status") != "SUCCEEDED" or outcome != "DRAFT_VERIFIED":
        raise SmokeError(f"product draft resume failed: status={resumed.get('status')} outcome={outcome} summary={resumed.get('result_summary')}")
    row = ctx.db.query(
        "shopops",
        "SELECT p.id, s.id FROM products p JOIN product_skus s ON s.product_id=p.id "
        f"WHERE p.store_id={_sql_lit(store_id)} AND p.spu_code={_sql_lit(spu)} LIMIT 1;",
    )
    if not row:
        raise SmokeError("draft product/sku not found after confirmation")
    product_id, sku_id = row[0][0], row[0][1]
    ctx.state["product_id"] = product_id
    ctx.state["sku_id"] = sku_id
    ctx.state["spu_code"] = spu
    chain["product_id"] = product_id
    chain["sku_id"] = sku_id
    chain["draft_decision_status"] = decision.get("status")
    _, product_payload = ctx.java.request(
        "GET", f"/api/ops/products/{product_id}",
        token=admin.token,
        store_id=store_id,
    )
    product_data = product_payload.get("data") or {}
    if str(product_data.get("status") or "").upper() != "DRAFT" or not product_data.get("skus"):
        raise SmokeError(f"product read verification failed: status={product_data.get('status')}")
    chain["draft_verified"] = {
        "status": product_data.get("status"),
        "version_no": product_data.get("current_version_no"),
        "sku_count": len(product_data.get("skus") or []),
    }

    publish_goal = f"商品工作流：发布商品 {product_id}"
    publish_started = time.monotonic()
    publish_run = _agent_run(ctx, admin, publish_goal)
    publish_detail = _wait_run(ctx, admin.token, publish_run)
    if publish_detail.get("status") != "WAITING_APPROVAL":
        _record_run(ctx, chain, "publish_proposal", publish_run, publish_detail, started=publish_started)
        raise SmokeError(f"product publish expected WAITING_APPROVAL, got {publish_detail.get('status')}: {publish_detail.get('result_summary')}")
    publish_approval = _latest_approval(publish_detail, mode="APPROVAL", action_type="PUBLISH_PRODUCT")
    publish_approval_id = publish_approval["approval_id"]
    chain["publish_approval_id"] = publish_approval_id
    _, mid_product = ctx.java.request("GET", f"/api/ops/products/{product_id}", token=admin.token, store_id=store_id)
    if str((mid_product.get("data") or {}).get("status") or "").upper() != "PENDING_REVIEW":
        raise SmokeError("product publish proposal did not enter PENDING_REVIEW")
    publish_decision = _decide(ctx, approver, publish_approval_id, "approve")
    _record_run(ctx, chain, "publish_proposal", publish_run, publish_detail, started=publish_started)
    publish_resume_started = time.monotonic()
    publish_resumed = _wait_run(ctx, admin.token, publish_run, until=TERMINAL_RUN_STATES)
    _record_run(ctx, chain, "publish_resume_verify", publish_run, publish_resumed, started=publish_resume_started)
    publish_outcome = (publish_resumed.get("result_summary") or {}).get("outcome")
    if publish_resumed.get("status") != "SUCCEEDED" or publish_outcome != "PUBLISH_VERIFIED":
        raise SmokeError(
            f"product publish resume failed: status={publish_resumed.get('status')} outcome={publish_outcome} "
            f"summary={publish_resumed.get('result_summary')}"
        )
    _, online_payload = ctx.java.request("GET", f"/api/ops/products/{product_id}", token=admin.token, store_id=store_id)
    online_data = online_payload.get("data") or {}
    if str(online_data.get("status") or "").upper() != "ONLINE":
        raise SmokeError(f"published product not ONLINE: {online_data.get('status')}")
    chain["publish_verified"] = {
        "status": online_data.get("status"),
        "version_no": online_data.get("current_version_no"),
        "decision_status": publish_decision.get("status"),
    }
    chain["status"] = "PASSED"
    print("[product] PASSED", flush=True)
    return chain


def chain_ads(ctx: Context) -> dict[str, Any]:
    chain: dict[str, Any] = {"name": "ads", "status": "RUNNING", "steps": [], "cost_microcents": 0}
    ctx.report.setdefault("chains", {})["ads"] = chain
    _seed_product_direct(ctx)
    admin = ctx.user("admin")
    approver = ctx.user("approver")
    store_id = ctx.state["store_id"]
    product_id = ctx.state["product_id"]
    name = f"LiveSmokeCampaign-{uuid.uuid4().hex[:6]}"
    _, campaign_payload = ctx.java.request(
        "POST", "/api/ops/ad-campaigns",
        token=admin.token,
        store_id=store_id,
        idempotency_key=_idem("campaign"),
        body={
            "product_id": product_id,
            "name": name,
            "budget_cents": 10000,
            "target_roas": 2.5,
            "start_at": "2026-12-01T00:00:00Z",
            "end_at": "2027-01-31T00:00:00Z",
        },
    )
    campaign_id = str((campaign_payload.get("data") or {}).get("id") or "")
    if not campaign_id:
        raise SmokeError("ad campaign fixture creation failed")
    ctx.db.exec(
        "shopops",
        f"UPDATE ad_campaigns SET status='ACTIVE', updated_at=NOW(3) "
        f"WHERE id={_sql_lit(campaign_id)} AND store_id={_sql_lit(store_id)};",
    )
    metrics_sql = []
    for stat_date, spend, revenue in (("2026-12-24", 10000, 500), ("2026-12-25", 10000, 500)):
        metrics_sql.append(
            "INSERT INTO ad_metrics_daily (id, store_id, campaign_id, stat_date, impressions, clicks, "
            "spend_cents, conversions, revenue_cents, import_batch_id, created_at, updated_at) VALUES ("
            f"{_sql_lit(_uuid())}, {_sql_lit(store_id)}, {_sql_lit(campaign_id)}, {_sql_lit(stat_date)}, "
            f"10000, 200, {spend}, 4, {revenue}, NULL, NOW(3), NOW(3));"
        )
    ctx.db.exec("shopops", "\n".join(metrics_sql))
    chain["campaign_id"] = campaign_id

    # Read: performance + low ROAS + anomaly evidence (real tools, no writes).
    for label, goal in (
        ("performance_read", f"广告工作流：查询广告表现 2026-12-23 到 2026-12-29，广告活动 {campaign_id}"),
        ("low_roas_read", "广告工作流：查找低ROAS广告活动 2026-12-23 到 2026-12-29"),
        ("anomaly_explain_read", f"广告工作流：解释广告异常，广告活动 {campaign_id}"),
    ):
        started = time.monotonic()
        run_id = _agent_run(ctx, admin, goal)
        detail = _wait_run(ctx, admin.token, run_id)
        _record_run(ctx, chain, label, run_id, detail, started=started)
        if detail.get("status") != "SUCCEEDED":
            raise SmokeError(f"ads {label} failed: {detail.get('status')} {detail.get('result_summary')}")
    if "query_ad_performance" not in chain["steps"][0]["tools"]:
        raise SmokeError("ads performance run did not call query_ad_performance")
    if "find_low_roas_campaigns" not in chain["steps"][1]["tools"]:
        raise SmokeError("ads low_roas run did not call find_low_roas_campaigns")
    if "explain_ad_anomaly" not in chain["steps"][2]["tools"]:
        raise SmokeError("ads anomaly explain run did not call explain_ad_anomaly")

    started = time.monotonic()
    goal = f"广告工作流：暂停广告活动 {campaign_id}"
    run_id = _agent_run(ctx, admin, goal)
    detail = _wait_run(ctx, admin.token, run_id)
    if detail.get("status") != "WAITING_APPROVAL":
        _record_run(ctx, chain, "pause_proposal", run_id, detail, started=started)
        raise SmokeError(f"ads pause expected WAITING_APPROVAL got {detail.get('status')}")
    approval = _latest_approval(detail, mode="APPROVAL", action_type="PAUSE_AD_CAMPAIGN")
    approval_id = approval["approval_id"]
    chain["pause_approval_id"] = approval_id
    _, before = ctx.java.request("GET", f"/api/ops/ad-campaigns/{campaign_id}", token=admin.token, store_id=store_id)
    if str((before.get("data") or {}).get("status") or "").upper() != "ACTIVE":
        raise SmokeError("campaign is not ACTIVE before pause approval")
    decision = _decide(ctx, approver, approval_id, "approve")
    _record_run(ctx, chain, "pause_proposal", run_id, detail, started=started)
    resume_started = time.monotonic()
    resumed = _wait_run(ctx, admin.token, run_id, until=TERMINAL_RUN_STATES)
    _record_run(ctx, chain, "pause_resume_verify", run_id, resumed, started=resume_started)
    outcome = (resumed.get("result_summary") or {}).get("outcome")
    if resumed.get("status") != "SUCCEEDED" or outcome != "CAMPAIGN_PAUSED":
        raise SmokeError(f"ads pause resume failed: {resumed.get('status')} {outcome} {resumed.get('result_summary')}")
    _, after = ctx.java.request("GET", f"/api/ops/ad-campaigns/{campaign_id}", token=admin.token, store_id=store_id)
    if str((after.get("data") or {}).get("status") or "").upper() != "PAUSED":
        raise SmokeError("campaign not PAUSED after approval")
    chain["pause_verified"] = {"status": after["data"].get("status"), "decision_status": decision.get("status")}

    budget_started = time.monotonic()
    budget_goal = f"广告工作流：调整广告活动 {campaign_id} 预算为 250 元"
    budget_run = _agent_run(ctx, admin, budget_goal)
    budget_detail = _wait_run(ctx, admin.token, budget_run)
    if budget_detail.get("status") != "WAITING_APPROVAL":
        _record_run(ctx, chain, "budget_proposal", budget_run, budget_detail, started=budget_started)
        raise SmokeError(f"ads budget expected WAITING_APPROVAL got {budget_detail.get('status')}: {budget_detail.get('result_summary')}")
    budget_approval = _latest_approval(budget_detail, mode="APPROVAL", action_type="UPDATE_AD_CAMPAIGN_BUDGET")
    budget_approval_id = budget_approval["approval_id"]
    chain["budget_approval_id"] = budget_approval_id
    _, before_budget = ctx.java.request("GET", f"/api/ops/ad-campaigns/{campaign_id}", token=admin.token, store_id=store_id)
    if int((before_budget.get("data") or {}).get("budget_cents") or 0) != 10000:
        raise SmokeError("campaign budget changed before approval")
    budget_decision = _decide(ctx, approver, budget_approval_id, "approve")
    _record_run(ctx, chain, "budget_proposal", budget_run, budget_detail, started=budget_started)
    budget_resume_started = time.monotonic()
    budget_resumed = _wait_run(ctx, admin.token, budget_run, until=TERMINAL_RUN_STATES)
    _record_run(ctx, chain, "budget_resume_verify", budget_run, budget_resumed, started=budget_resume_started)
    budget_outcome = (budget_resumed.get("result_summary") or {}).get("outcome")
    if budget_resumed.get("status") != "SUCCEEDED" or budget_outcome != "CAMPAIGN_BUDGET_UPDATED":
        raise SmokeError(f"ads budget resume failed: {budget_resumed.get('status')} {budget_outcome} {budget_resumed.get('result_summary')}")
    _, after_budget = ctx.java.request("GET", f"/api/ops/ad-campaigns/{campaign_id}", token=admin.token, store_id=store_id)
    if int((after_budget.get("data") or {}).get("budget_cents") or 0) != 25000:
        raise SmokeError("campaign budget not 25000 after approval")
    chain["budget_verified"] = {
        "budget_cents": (after_budget.get("data") or {}).get("budget_cents"),
        "status": (after_budget.get("data") or {}).get("status"),
        "decision_status": budget_decision.get("status"),
    }

    resume_started = time.monotonic()
    resume_goal = f"广告工作流：恢复广告活动 {campaign_id}"
    resume_run = _agent_run(ctx, admin, resume_goal)
    resume_detail = _wait_run(ctx, admin.token, resume_run)
    if resume_detail.get("status") != "WAITING_CONFIRMATION":
        _record_run(ctx, chain, "resume_confirmation_proposal", resume_run, resume_detail, started=resume_started)
        raise SmokeError(f"ads resume expected WAITING_CONFIRMATION got {resume_detail.get('status')}: {resume_detail.get('result_summary')}")
    resume_approval = _latest_approval(resume_detail, mode="CONFIRMATION", action_type="RESUME_AD_CAMPAIGN")
    resume_approval_id = resume_approval["approval_id"]
    chain["resume_confirmation_id"] = resume_approval_id
    _, before_resume = ctx.java.request("GET", f"/api/ops/ad-campaigns/{campaign_id}", token=admin.token, store_id=store_id)
    if str((before_resume.get("data") or {}).get("status") or "").upper() != "PAUSED":
        raise SmokeError("campaign not PAUSED before resume confirmation")
    resume_decision = _decide(ctx, admin, resume_approval_id, "confirm")
    _record_run(ctx, chain, "resume_confirmation_proposal", resume_run, resume_detail, started=resume_started)
    resume_resume_started = time.monotonic()
    resume_final = _wait_run(ctx, admin.token, resume_run, until=TERMINAL_RUN_STATES)
    _record_run(ctx, chain, "resume_confirmation_verify", resume_run, resume_final, started=resume_resume_started)
    resume_outcome = (resume_final.get("result_summary") or {}).get("outcome")
    if resume_final.get("status") != "SUCCEEDED" or resume_outcome != "CAMPAIGN_RESUMED":
        raise SmokeError(f"ads resume failed: {resume_final.get('status')} {resume_outcome} {resume_final.get('result_summary')}")
    _, final_campaign = ctx.java.request("GET", f"/api/ops/ad-campaigns/{campaign_id}", token=admin.token, store_id=store_id)
    final_data = final_campaign.get("data") or {}
    if str(final_data.get("status") or "").upper() != "ACTIVE" or int(final_data.get("budget_cents") or 0) != 25000:
        raise SmokeError(f"campaign final state mismatch: {final_data.get('status')} {final_data.get('budget_cents')}")
    chain["resume_verified"] = {
        "status": final_data.get("status"),
        "budget_cents": final_data.get("budget_cents"),
        "decision_status": resume_decision.get("status"),
    }
    chain["status"] = "PASSED"
    print("[ads] PASSED", flush=True)
    return chain


def chain_inventory(ctx: Context) -> dict[str, Any]:
    chain: dict[str, Any] = {"name": "inventory", "status": "RUNNING", "steps": [], "cost_microcents": 0}
    ctx.report.setdefault("chains", {})["inventory"] = chain
    _seed_product_direct(ctx)
    _seed_order(ctx)
    admin = ctx.user("admin")
    approver = ctx.user("approver")
    store_id = ctx.state["store_id"]
    sku_id = ctx.state["sku_id"]
    chain["sku_id"] = sku_id

    for label, goal in (
        ("low_stock_read", "库存工作流：查询低库存商品"),
        ("sales_trend_read", f"库存工作流：查询 SKU {sku_id} 销量趋势，近7天"),
        ("forecast_read", f"库存工作流：预测 SKU {sku_id} 库存"),
    ):
        started = time.monotonic()
        run_id = _agent_run(ctx, admin, goal)
        detail = _wait_run(ctx, admin.token, run_id)
        _record_run(ctx, chain, label, run_id, detail, started=started)
        if detail.get("status") != "SUCCEEDED":
            raise SmokeError(f"inventory {label} failed: {detail.get('status')} {detail.get('result_summary')}")
    expected_tools = {
        "low_stock_read": "list_low_stock_products",
        "sales_trend_read": "get_sales_trend",
        "forecast_read": "get_inventory_forecast",
    }
    for step in chain["steps"]:
        tool_name = expected_tools.get(step["step"])
        if tool_name and tool_name not in step["tools"]:
            raise SmokeError(f"inventory {step['step']} missing tool {tool_name}: {step['tools']}")

    # Purchase order APPROVAL.
    purchase_payload = {
        "quantity": 20,
        "supplier": "LiveSmokeSupplier",
        "expected_at": "2027-01-05T00:00:00Z",
    }
    started = time.monotonic()
    purchase_goal = (
        f"库存工作流：为 SKU {sku_id} 提交采购单 " + json.dumps(purchase_payload, ensure_ascii=False)
    )
    purchase_run = _agent_run(ctx, admin, purchase_goal)
    purchase_detail = _wait_run(ctx, admin.token, purchase_run)
    if purchase_detail.get("status") != "WAITING_APPROVAL":
        _record_run(ctx, chain, "purchase_proposal", purchase_run, purchase_detail, started=started)
        raise SmokeError(f"purchase expected WAITING_APPROVAL got {purchase_detail.get('status')}: {purchase_detail.get('result_summary')}")
    purchase_approval = _latest_approval(purchase_detail, mode="APPROVAL", action_type="CREATE_PURCHASE_ORDER")
    purchase_approval_id = purchase_approval["approval_id"]
    chain["purchase_approval_id"] = purchase_approval_id
    before_po = int(ctx.db.query(
        "shopops",
        f"SELECT COUNT(*) FROM purchase_orders WHERE store_id={_sql_lit(store_id)} "
        f"AND sku_id={_sql_lit(sku_id)};",
    )[0][0] or 0)
    if before_po != 0:
        raise SmokeError("purchase order created before approval")
    purchase_decision = _decide(ctx, approver, purchase_approval_id, "approve")
    _record_run(ctx, chain, "purchase_proposal", purchase_run, purchase_detail, started=started)
    purchase_resume_started = time.monotonic()
    purchase_resumed = _wait_run(ctx, admin.token, purchase_run, until=TERMINAL_RUN_STATES)
    _record_run(ctx, chain, "purchase_resume_verify", purchase_run, purchase_resumed, started=purchase_resume_started)
    purchase_outcome = (purchase_resumed.get("result_summary") or {}).get("outcome")
    if purchase_resumed.get("status") != "SUCCEEDED" or purchase_outcome != "PURCHASE_VERIFIED":
        raise SmokeError(f"purchase resume failed: {purchase_resumed.get('status')} {purchase_outcome} {purchase_resumed.get('result_summary')}")
    purchase_count = int(ctx.db.query(
        "shopops",
        f"SELECT COUNT(*) FROM purchase_orders WHERE store_id={_sql_lit(store_id)} "
        f"AND approval_id={_sql_lit(purchase_approval_id)};",
    )[0][0] or 0)
    if purchase_count != 1:
        raise SmokeError(f"purchase order idempotency failed: count={purchase_count}")

    # Inventory adjustment APPROVAL: verify stock changes and no duplicate log.
    inventory_before = ctx.db.query(
        "shopops",
        f"SELECT on_hand, version FROM inventory WHERE store_id={_sql_lit(store_id)} "
        f"AND sku_id={_sql_lit(sku_id)};",
    )[0]
    before_on_hand = int(inventory_before[0])
    adjust_payload = {"sku_id": sku_id, "delta": 15, "reason": "LiveSmokeStocktake"}
    adjust_started = time.monotonic()
    adjust_goal = (
        f"库存工作流：调整 SKU {sku_id} 库存 " + json.dumps(adjust_payload, ensure_ascii=False)
    )
    adjust_run = _agent_run(ctx, admin, adjust_goal)
    adjust_detail = _wait_run(ctx, admin.token, adjust_run)
    if adjust_detail.get("status") != "WAITING_APPROVAL":
        _record_run(ctx, chain, "adjustment_proposal", adjust_run, adjust_detail, started=adjust_started)
        raise SmokeError(f"adjustment expected WAITING_APPROVAL got {adjust_detail.get('status')}: {adjust_detail.get('result_summary')}")
    adjust_approval = _latest_approval(adjust_detail, mode="APPROVAL", action_type="ADJUST_INVENTORY")
    adjust_approval_id = adjust_approval["approval_id"]
    chain["adjust_approval_id"] = adjust_approval_id
    mid_on_hand = int(ctx.db.query(
        "shopops",
        f"SELECT on_hand FROM inventory WHERE store_id={_sql_lit(store_id)} AND sku_id={_sql_lit(sku_id)};",
    )[0][0])
    if mid_on_hand != before_on_hand:
        raise SmokeError("inventory changed before approval")
    adjust_decision = _decide(ctx, approver, adjust_approval_id, "approve")
    _record_run(ctx, chain, "adjustment_proposal", adjust_run, adjust_detail, started=adjust_started)
    adjust_resume_started = time.monotonic()
    adjust_resumed = _wait_run(ctx, admin.token, adjust_run, until=TERMINAL_RUN_STATES)
    _record_run(ctx, chain, "adjustment_resume_verify", adjust_run, adjust_resumed, started=adjust_resume_started)
    adjust_outcome = (adjust_resumed.get("result_summary") or {}).get("outcome")
    if adjust_resumed.get("status") != "SUCCEEDED" or adjust_outcome != "ADJUSTMENT_VERIFIED":
        raise SmokeError(f"adjustment resume failed: {adjust_resumed.get('status')} {adjust_outcome} {adjust_resumed.get('result_summary')}")
    after_on_hand = int(ctx.db.query(
        "shopops",
        f"SELECT on_hand FROM inventory WHERE store_id={_sql_lit(store_id)} AND sku_id={_sql_lit(sku_id)};",
    )[0][0])
    if after_on_hand != before_on_hand + 15:
        raise SmokeError(f"inventory delta mismatch: before={before_on_hand} after={after_on_hand}")
    log_count = int(ctx.db.query(
        "shopops",
        f"SELECT COUNT(*) FROM inventory_logs WHERE store_id={_sql_lit(store_id)} "
        f"AND sku_id={_sql_lit(sku_id)} AND biz_id={_sql_lit(adjust_approval_id)};",
    )[0][0] or 0)
    if log_count != 1:
        raise SmokeError(f"inventory adjustment log not idempotent: count={log_count}")
    chain["purchase_verified"] = {
        "purchase_order_count": purchase_count,
        "decision_status": purchase_decision.get("status"),
    }
    chain["adjustment_verified"] = {
        "before_on_hand": before_on_hand,
        "after_on_hand": after_on_hand,
        "inventory_log_count": log_count,
        "decision_status": adjust_decision.get("status"),
    }
    chain["status"] = "PASSED"
    print("[inventory] PASSED", flush=True)
    return chain


def _create_ticket(ctx: Context, *, order_id: str | None, content: str, intent: str | None) -> str:
    buyer = ctx.user("buyer")
    body: dict[str, Any] = {"content": content}
    if order_id:
        body["order_id"] = order_id
    if intent:
        body["intent"] = intent
    _, payload = ctx.java.request(
        "POST", "/api/mall/support/tickets",
        token=buyer.token,
        store_id=ctx.state["store_id"],
        body=body,
        client_ip=f"203.0.113.{100 + (int(uuid.uuid4().int) % 100)}",
    )
    ticket_id = str((payload.get("data") or {}).get("id") or "")
    if not ticket_id:
        raise SmokeError("support ticket creation missing id")
    return ticket_id


def _run_customer_ticket(
    ctx: Context,
    chain: dict[str, Any],
    *,
    label: str,
    ticket_id: str,
    confirm_message: bool,
    expected_outcome: str,
) -> dict[str, Any]:
    admin = ctx.user("admin")
    started = time.monotonic()
    goal = f"客服工作流：处理客服工单 {ticket_id}"
    run_id = _agent_run(ctx, admin, goal)
    detail = _wait_run(ctx, admin.token, run_id, timeout=300.0)
    if detail.get("status") != "WAITING_CONFIRMATION":
        _record_run(ctx, chain, label, run_id, detail, started=started)
        raise SmokeError(
            f"customer {label} expected WAITING_CONFIRMATION got {detail.get('status')}: {detail.get('result_summary')}"
        )
    approval = _latest_approval(detail, mode="CONFIRMATION", action_type="SEND_CUSTOMER_REPLY")
    approval_id = approval["approval_id"]
    ticket_before = _ops_ticket(ctx, ticket_id)
    draft_messages = [m for m in ticket_before.get("messages") or [] if str(m.get("status")) == "DRAFT"]
    if not draft_messages:
        raise SmokeError("customer reply draft missing before confirmation")
    if confirm_message:
        decision = _decide(ctx, admin, approval_id, "confirm")
        _record_run(ctx, chain, label, run_id, detail, started=started)
        resume_started = time.monotonic()
        resumed = _wait_run(ctx, admin.token, run_id, until=TERMINAL_RUN_STATES, timeout=180.0)
        _record_run(ctx, chain, f"{label}_resume_verify", run_id, resumed, started=resume_started)
        outcome = (resumed.get("result_summary") or {}).get("outcome")
        if resumed.get("status") != "SUCCEEDED" or outcome != expected_outcome:
            raise SmokeError(
                f"customer {label} resume failed: {resumed.get('status')} {outcome} {resumed.get('result_summary')}"
            )
        ticket_after = _ops_ticket(ctx, ticket_id)
        sent_messages = [m for m in ticket_after.get("messages") or [] if str(m.get("status")) == "SENT" and str(m.get("sender_type")) == "AGENT"]
        if not sent_messages:
            raise SmokeError("customer reply not SENT after confirmation")
        detail["_final"] = resumed
        detail["_approval_id"] = approval_id
        detail["_decision_status"] = decision.get("status")
        detail["_ticket_after"] = ticket_after
        detail["_citations"] = sent_messages[-1].get("citations_json") or []
        return detail
    _record_run(ctx, chain, label, run_id, detail, started=started)
    return detail


def _ops_ticket(ctx: Context, ticket_id: str) -> dict[str, Any]:
    admin = ctx.user("admin")
    _, payload = ctx.java.request(
        "GET", f"/api/ops/support/tickets/{ticket_id}",
        token=admin.token,
        store_id=ctx.state["store_id"],
    )
    return payload.get("data") or {}


def chain_customer(ctx: Context) -> dict[str, Any]:
    chain: dict[str, Any] = {"name": "customer", "status": "RUNNING", "steps": [], "cost_microcents": 0}
    ctx.report.setdefault("chains", {})["customer"] = chain
    _seed_product_direct(ctx)
    _seed_order(ctx)
    admin = ctx.user("admin")
    buyer = ctx.user("buyer")
    store_id = ctx.state["store_id"]
    order_id = ctx.state["order_id"]
    product_id = ctx.state["product_id"]

    # Ticket 1: ambiguous complaint wording -> must call real LLM intent recognition, RAG SOP/policy
    # citations, DRAFT reply then confirmation -> SENT.
    complaint_text = (
        f"我对这次购物体验非常不满，订单 {order_id} 里商品 {product_id} 与页面介绍存在明显差距，"
        "请按客服规范认真处理并给我答复。"
    )
    ticket_id = _create_ticket(ctx, order_id=order_id, content=complaint_text, intent="COMPLAINT")
    result = _run_customer_ticket(
        ctx, chain, label="complaint_rag_send", ticket_id=ticket_id,
        confirm_message=True, expected_outcome="SENT",
    )
    run_id = result["run_id"]
    # Intent recognition really called LLM and RAG returned citations with source metadata.
    model_calls = _model_calls_summary(ctx, run_id)
    if "intent" not in model_calls["purposes"]:
        raise SmokeError(f"customer intent LLM was not called: purposes={model_calls['purposes']}")
    tools = _tool_call_names(ctx, run_id)
    if "search_sop" not in tools and "search_policy" not in tools:
        raise SmokeError(f"customer RAG tool not called: tools={tools}")
    if "draft_customer_reply" not in tools or "send_customer_reply" not in tools:
        raise SmokeError(f"customer draft/send tools missing: tools={tools}")
    citations = result.get("_citations") or []
    if not citations:
        raise SmokeError("customer RAG citations missing")
    chain["complaint"] = {
        "ticket_id": ticket_id,
        "run_id": run_id,
        "approval_id": result.get("_approval_id"),
        "decision_status": result.get("_decision_status"),
        "intent_calls": model_calls["purposes"],
        "tools": tools,
        "citations_count": len(citations),
        "citation_sample": citations[0],
        "final_ticket_status": result["_ticket_after"].get("status"),
    }
    model_used_primary = any(
        m not in {"fake-model", "unknown"} for m in model_calls["models"]
    )
    if not model_used_primary:
        raise SmokeError(f"customer call did not use real model: {model_calls['models']}")

    # Ticket 2: logistics Java read tool.
    logistics_ticket = _create_ticket(
        ctx, order_id=order_id, content=f"我的订单 {order_id} 物流到哪了？", intent="LOGISTICS"
    )
    logistics_result = _run_customer_ticket(
        ctx, chain, label="logistics_send", ticket_id=logistics_ticket,
        confirm_message=True, expected_outcome="SENT",
    )
    logistics_tools = _tool_call_names(ctx, logistics_result["run_id"])
    if "get_logistics_status" not in logistics_tools:
        raise SmokeError(f"customer logistics tool missing: {logistics_tools}")
    chain["logistics"] = {
        "ticket_id": logistics_ticket,
        "tools": logistics_tools,
        "approval_id": logistics_result.get("_approval_id"),
        "final_ticket_status": logistics_result["_ticket_after"].get("status"),
    }

    # Ticket 3: order detail + inventory Java read tools.
    inventory_ticket = _create_ticket(
        ctx, order_id=order_id, content=f"订单 {order_id} 的库存还有吗？", intent="INVENTORY"
    )
    inventory_result = _run_customer_ticket(
        ctx, chain, label="inventory_send", ticket_id=inventory_ticket,
        confirm_message=True, expected_outcome="SENT",
    )
    inventory_tools = _tool_call_names(ctx, inventory_result["run_id"])
    if "get_order_detail" not in inventory_tools or "get_inventory" not in inventory_tools:
        raise SmokeError(f"customer order/inventory tools missing: {inventory_tools}")
    chain["inventory"] = {
        "ticket_id": inventory_ticket,
        "tools": inventory_tools,
        "approval_id": inventory_result.get("_approval_id"),
        "final_ticket_status": inventory_result["_ticket_after"].get("status"),
    }

    # Ticket 4: product detail Java read tool.
    product_ticket = _create_ticket(
        ctx, order_id=order_id, content=f"帮我查一下商品 {product_id} 的详情", intent="PRODUCT_INFO"
    )
    product_result = _run_customer_ticket(
        ctx, chain, label="product_info_send", ticket_id=product_ticket,
        confirm_message=True, expected_outcome="SENT",
    )
    product_tools = _tool_call_names(ctx, product_result["run_id"])
    if "get_product" not in product_tools:
        raise SmokeError(f"customer product tool missing: {product_tools}")
    chain["product_info"] = {
        "ticket_id": product_ticket,
        "tools": product_tools,
        "approval_id": product_result.get("_approval_id"),
        "final_ticket_status": product_result["_ticket_after"].get("status"),
    }

    # No-answer RAG validation (must not fabricate).
    status, search_payload = ctx.agent.request(
        "POST", "/api/agent/knowledge/search",
        token=admin.token,
        body={
            "store_id": store_id,
            "query": "火星基地披萨配方与量子咖啡机维修指南",
            "top_k": 5,
        },
        timeout=180.0,
    )
    search_data = search_payload.get("data") or {}
    if status != 200 or (search_data.get("items") or []):
        raise SmokeError(f"no-answer knowledge query returned evidence: {search_payload}")
    chain["no_answer"] = {"status": status, "items": len(search_data.get("items") or [])}

    # Cross-user/unauthorized validation (must be denied without ticket content).
    denied_status, denied_payload = ctx.java.request(
        "GET", f"/api/ops/support/tickets/{ticket_id}",
        token=buyer.token,
        store_id=store_id,
        allow_error=True,
    )
    if denied_status not in (401, 403, 404):
        raise SmokeError(f"unauthorized ops ticket read was not denied: HTTP {denied_status}")
    if isinstance(denied_payload.get("data"), dict) and denied_payload["data"].get("id"):
        raise SmokeError("unauthorized ticket response leaked data")
    agent_denied_status, agent_denied_payload = ctx.agent.request(
        "GET", f"/api/agent/runs/{run_id}",
        token=buyer.token,
        allow_error=True,
    )
    if agent_denied_status not in (401, 403, 404):
        raise SmokeError(f"cross-user agent run read was not denied: HTTP {agent_denied_status}")
    if (agent_denied_payload.get("data") or {}).get("run_id"):
        raise SmokeError("cross-user agent run response leaked data")
    chain["authorization_denied"] = {
        "ops_ticket_http": denied_status,
        "agent_run_http": agent_denied_status,
    }
    chain["status"] = "PASSED"
    print("[customer] PASSED", flush=True)
    return chain


def _demo_snapshot(db: MySql) -> dict[str, str]:
    rows = db.query("shopops", "SELECT id FROM stores WHERE store_type='DEMO' ORDER BY id;")
    demo_ids = [row[0] for row in rows if row]
    if not demo_ids:
        return {}
    in_clause = ",".join(_sql_lit(item) for item in demo_ids)
    snapshot: dict[str, str] = {}
    for table in db.tables_with("shopops", "store_id"):
        raw = db._run(
            "shopops",
            f"SELECT * FROM `{table}` WHERE store_id IN ({in_clause}) ORDER BY 1;",
        )
        snapshot[table] = hashlib.sha256(raw.encode("utf-8")).hexdigest()
    return snapshot


def _cleanup(ctx: Context) -> dict[str, Any]:
    store_id = ctx.state.get("store_id")
    user_ids = [str(item) for item in (ctx.state.get("user_ids") or [])]
    result: dict[str, Any] = {"business_rows_deleted": 0, "agent_rows_deleted": 0}
    if not store_id and not user_ids:
        result["verified"] = True
        return result
    store_lit = _sql_lit(store_id) if store_id else None
    user_lits = ",".join(_sql_lit(item) for item in user_ids)
    business_tables = ctx.db.tables_with("shopops", "store_id")
    before_counts: dict[str, int] = {}
    outbox_event_ids: list[str] = []
    if store_lit is not None:
        for table in business_tables:
            rows = ctx.db.query("shopops", f"SELECT COUNT(*) FROM `{table}` WHERE store_id={store_lit};")
            count = int(rows[0][0] or 0) if rows and rows[0] else 0
            if count:
                before_counts[table] = count
        if "outbox_events" in business_tables:
            outbox_event_ids = [
                row[0] for row in ctx.db.query(
                    "shopops", f"SELECT event_id FROM outbox_events WHERE store_id={store_lit};"
                ) if row and row[0]
            ]
    statements = ["SET FOREIGN_KEY_CHECKS=0;"]
    for table in business_tables:
        if store_lit is not None:
            statements.append(f"DELETE FROM `{table}` WHERE store_id={store_lit};")
    if user_lits:
        user_tables = set(ctx.db.tables_with("shopops", "user_id"))
        for table in ("store_members", "auth_sessions", "user_addresses", "notifications"):
            if table in user_tables:
                statements.append(f"DELETE FROM `{table}` WHERE user_id IN ({user_lits});")
        if "audit_logs" in business_tables or "audit_logs" in ctx.db.tables_with("shopops", "actor_id"):
            statements.append(f"DELETE FROM `audit_logs` WHERE actor_id IN ({user_lits});")
    if store_lit is not None:
        statements.append(f"DELETE FROM `store_members` WHERE store_id={store_lit};")
        statements.append(f"DELETE FROM `stores` WHERE id={store_lit};")
    if user_lits:
        statements.append(f"DELETE FROM `users` WHERE id IN ({user_lits});")
    if outbox_event_ids and "processed_events" in ctx.db.tables_with("shopops", "event_id"):
        event_lits = ",".join(_sql_lit(item) for item in outbox_event_ids)
        statements.append(f"DELETE FROM `processed_events` WHERE event_id IN ({event_lits});")
    statements.append("SET FOREIGN_KEY_CHECKS=1;")
    ctx.db.exec("shopops", "\n".join(statements))
    result["business_rows_deleted"] = sum(before_counts.values())
    result["business_tables_with_rows"] = before_counts
    result["outbox_events_seen"] = len(outbox_event_ids)

    # Agent DB cleanup by run_id/store_id/user_id.
    run_ids: list[str] = []
    if store_lit is not None:
        run_ids += [row[0] for row in ctx.db.query(
            "shopops_agent", f"SELECT id FROM agent_runs WHERE store_id={store_lit};"
        ) if row]
    if user_lits:
        run_ids += [row[0] for row in ctx.db.query(
            "shopops_agent", f"SELECT id FROM agent_runs WHERE user_id IN ({user_lits});"
        ) if row]
    run_ids = sorted(set(run_ids))
    agent_row_counts: dict[str, int] = {}
    run_lits = ",".join(_sql_lit(item) for item in run_ids)
    agent_tables = ctx.db.query("shopops_agent", "SHOW TABLES;")
    all_agent_tables = [row[0] for row in agent_tables if row and row[0]]
    agent_run_id_tables = ctx.db.tables_with("shopops_agent", "run_id")
    agent_store_tables = ctx.db.tables_with("shopops_agent", "store_id")
    agent_user_tables = ctx.db.tables_with("shopops_agent", "user_id")
    for table in sorted(set(agent_run_id_tables) | set(agent_store_tables) | set(agent_user_tables)):
        if table not in all_agent_tables:
            continue
        parts = []
        if run_ids and table in agent_run_id_tables:
            parts.append(f"run_id IN ({run_lits})")
        if store_lit is not None and table in agent_store_tables:
            parts.append(f"store_id={store_lit}")
        if user_lits and table in agent_user_tables:
            parts.append(f"user_id IN ({user_lits})")
        if parts:
            rows = ctx.db.query(
                "shopops_agent", f"SELECT COUNT(*) FROM `{table}` WHERE {' OR '.join(parts)};"
            )
            count = int(rows[0][0] or 0) if rows and rows[0] else 0
            if count:
                agent_row_counts[table] = count
    agent_statements = ["SET FOREIGN_KEY_CHECKS=0;"]
    for table in agent_run_id_tables:
        if run_ids:
            agent_statements.append(f"DELETE FROM `{table}` WHERE run_id IN ({run_lits});")
    for table in agent_store_tables:
        if store_lit is not None:
            agent_statements.append(f"DELETE FROM `{table}` WHERE store_id={store_lit};")
    for table in agent_user_tables:
        if user_lits:
            agent_statements.append(f"DELETE FROM `{table}` WHERE user_id IN ({user_lits});")
    if store_lit is not None:
        agent_statements.append(f"DELETE FROM agent_runs WHERE store_id={store_lit};")
    if user_lits:
        agent_statements.append(f"DELETE FROM agent_runs WHERE user_id IN ({user_lits});")
    agent_statements.append("SET FOREIGN_KEY_CHECKS=1;")
    ctx.db.exec("shopops_agent", "\n".join(agent_statements))
    result["agent_rows_deleted"] = sum(agent_row_counts.values())
    result["agent_tables_with_rows"] = agent_row_counts
    result["agent_run_ids_deleted"] = run_ids

    # Verify temp store/users/runs are gone.
    verification = True
    if store_lit is not None:
        store_left = int(ctx.db.query("shopops", f"SELECT COUNT(*) FROM stores WHERE id={store_lit};")[0][0] or 0)
        verification = verification and store_left == 0
        for table in business_tables:
            count = int(ctx.db.query(
                "shopops", f"SELECT COUNT(*) FROM `{table}` WHERE store_id={store_lit};"
            )[0][0] or 0)
            if count:
                verification = False
        if run_ids:
            left = int(ctx.db.query(
                "shopops_agent", f"SELECT COUNT(*) FROM agent_runs WHERE store_id={store_lit};"
            )[0][0] or 0)
            verification = verification and left == 0
    if user_lits:
        users_left = int(ctx.db.query(
            "shopops", f"SELECT COUNT(*) FROM users WHERE id IN ({user_lits});"
        )[0][0] or 0)
        verification = verification and users_left == 0
    result["verified"] = verification
    return result


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--only", choices=["product", "ads", "inventory", "customer"], action="append")
    parser.add_argument("--keep", action="store_true", help="debug only: skip temp cleanup")
    parser.add_argument("--java-url", default=os.environ.get("JAVA_BASE_URL", DEFAULT_JAVA_URL))
    parser.add_argument("--agent-url", default=os.environ.get("AGENT_BASE_URL", DEFAULT_AGENT_URL))
    args = parser.parse_args()
    java = Api(args.java_url)
    agent = Api(args.agent_url, timeout=120.0)
    db = MySql()
    ctx = Context(java=java, agent=agent, db=db)
    selected = args.only or ["product", "ads", "inventory", "customer"]
    started_all = time.monotonic()
    demo_before = _demo_snapshot(db)
    ctx.report["demo_before_digest"] = hashlib.sha256(
        json.dumps(demo_before, sort_keys=True).encode("utf-8")
    ).hexdigest()
    try:
        _setup(ctx)
        if "ads" in selected or "inventory" in selected or "customer" in selected:
            # Ensure a product exists if running chains without the product chain.
            if "product" not in selected:
                _seed_product_direct(ctx)
        for name in selected:
            chain_started = time.monotonic()
            try:
                if name == "product":
                    chain_product(ctx)
                elif name == "ads":
                    chain_ads(ctx)
                elif name == "inventory":
                    chain_inventory(ctx)
                elif name == "customer":
                    chain_customer(ctx)
            except Exception as exc:
                chain = ctx.report.setdefault("chains", {}).setdefault(
                    name, {"name": name, "steps": [], "cost_microcents": 0}
                )
                chain["status"] = "FAILED"
                chain["error"] = f"{type(exc).__name__}: {str(exc)[:500]}"
                chain["elapsed_seconds"] = round(time.monotonic() - chain_started, 2)
                print(f"[{name}] FAILED: {chain['error']}", flush=True)
                raise
            else:
                chain = ctx.report["chains"][name]
                chain["elapsed_seconds"] = round(time.monotonic() - chain_started, 2)
    except Exception as exc:
        ctx.report["error"] = f"{type(exc).__name__}: {str(exc)[:500]}"
        print(f"[smoke] ERROR: {ctx.report['error']}", flush=True)
    finally:
        if not args.keep:
            try:
                ctx.report["cleanup"] = _cleanup(ctx)
            except Exception as exc:
                ctx.report["cleanup"] = {"error": f"{type(exc).__name__}: {str(exc)[:300]}"}
        else:
            ctx.report["cleanup"] = {"skipped": True}
        try:
            demo_after = _demo_snapshot(db)
            ctx.report["demo_after_digest"] = hashlib.sha256(
                json.dumps(demo_after, sort_keys=True).encode("utf-8")
            ).hexdigest()
            ctx.report["demo_unchanged"] = demo_before == demo_after
            if demo_before != demo_after:
                changed = [k for k in sorted(set(demo_before) | set(demo_after)) if demo_before.get(k) != demo_after.get(k)]
                ctx.report["demo_changed_tables"] = changed
        except Exception as exc:
            ctx.report["demo_verify_error"] = f"{type(exc).__name__}: {str(exc)[:200]}"
        ctx.report["elapsed_seconds"] = round(time.monotonic() - started_all, 2)
        java.close()
        agent.close()
    print("SMOKE_REPORT=" + json.dumps(ctx.report, ensure_ascii=False, sort_keys=True), flush=True)
    chains = ctx.report.get("chains") or {}
    if ctx.report.get("error"):
        return 1
    return 0 if all(chain.get("status") == "PASSED" for chain in chains.values()) and len(chains) == len(selected) else 1


if __name__ == "__main__":
    raise SystemExit(main())
