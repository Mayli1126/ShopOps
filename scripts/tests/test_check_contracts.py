"""Unit tests for scripts/check-contracts.

Standard library only. Builds a synthetic golden fixture in a temporary
directory, then mutates one artifact per negative test. Never touches the
real specs/ or root documents.
"""

import csv
import json
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts" / "check-contracts"

PRD_NAME = "ShopOps电商运营Agent平台需求与技术方案.md"
IMP_NAME = "ShopOps开发实施文档.md"
CSV_HEADER = ["acceptance_id", "prd_section", "contract_clause", "tables", "apis", "tools",
              "test_class_or_case", "task_ids", "notes"]

CODES = ["VALIDATION_ERROR", "FORBIDDEN", "TOOL_FAILED"]
EVENTS = ["order.created", "order.paid"]
AP_ACTIONS = [f"APP_ACTION_{i:02d}" for i in range(1, 16)]
CONF_ACTIONS = [f"CONF_ACTION_{i:02d}" for i in range(1, 15)]
TOOLS = [f"tool_{i:02d}" for i in range(1, 63)]
CONFIG_KEYS = ["cfg_a", "cfg_b"]
ENVELOPE_FIELDS = ["event_id", "event_type", "occurred_at", "trace_id", "store_id",
                   "aggregate_type", "aggregate_id", "aggregate_version", "payload"]


class Fixture:
    def __init__(self, root):
        self.root = pathlib.Path(root)
        self.spec = self.root / "specs"
        self.docs = self.root / "docs"
        self.docs_adr = self.docs / "adr"
        self._build()

    def write_json(self, rel, obj):
        p = self.spec / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(json.dumps(obj, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        return p

    def write_text(self, path, text):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
        return path

    def _build(self):
        self.spec.mkdir(parents=True, exist_ok=True)
        self.docs_adr.mkdir(parents=True, exist_ok=True)

        # ---- PRD: 99 acceptance IDs in tables ----
        prd_lines = ["# PRD Fixture", "", "## 6.1 全局验收标准", ""]
        for g in [f"G-{i:02d}" for i in range(1, 16)]:
            prd_lines.append(f"| {g} | fixture |")
        for prefix in ("P", "I", "A", "C", "O", "M", "MK"):
            prd_lines.append("")
            prd_lines.append("| 编号 | 场景 |")
            for i in range(1, 13):
                prd_lines.append(f"| {prefix}-{i:02d} | fixture |")
        self.write_text(self.root / PRD_NAME, "\n".join(prd_lines) + "\n")

        # ---- IMP ----
        imp = []
        imp += ["# IMP Fixture", "", "## 1. 全局约定", "",
                "### 1.6 稳定错误码", "", "| 分组 | 错误码 |", "|---|---|"]
        for c in CODES:
            imp.append(f"| 通用 | `{c}` |")
        imp += ["", "### 1.9 事务、Outbox 与事件", "", "事件外层统一：", "", "```json",
                json.dumps({k: "x" for k in ENVELOPE_FIELDS}, ensure_ascii=False), "```", "",
                "| 领域 | 事件 |", "|---|---|",
                "| 订单 | `order.created`、`order.paid` |",
                "", "### 1.11 配置与默认阈值", "", "| 配置键 | 默认值 | 说明 |", "|---|---|---|"]
        for k in CONFIG_KEYS:
            imp.append(f"| `{k}` | 1 | fixture |")
        imp += ["", "## 3. 数据模型", "", "### 3.2 `shopops` 业务表", "",
                "#### 3.2.1 身份与店铺", "", "| 表 | 关键字段 |", "|---|---|",
                "| `table_a` | id |", "| `table_b` | id |",
                "", "### 3.3 `shopops_agent` Agent 与知识表", "", "| 表 | 关键字段 |", "|---|---|",
                "| `agent_table_a` | id |", "| `agent_table_b` | id |"]

        # §4.1-§4.10 business state tables
        imp += ["", "## 4. 状态机"]
        for i in range(1, 11):
            s1, s2 = f"M{i}_A", f"M{i}_B"
            imp += ["", f"### 4.{i} Machine {i}", "", "| 当前状态 | 目标状态 | 触发 |", "|---|---|---|",
                    f"| {s1} | {s2} | t |"]

        # §4.11 agent run minimal machine matching fixture agent-states
        imp += ["", "### 4.11 Agent Run", "", "| 当前状态 | 目标状态 | 触发 |", "|---|---|---|",
                "| PENDING | RUNNING | claim |",
                "| RUNNING | SUCCEEDED | done |",
                "| RUNNING | FAILED | fail |",
                "| RUNNING | MANUAL | takeover |",
                "| RUNNING | CANCELLED | cancel |",
                "", "`SUCCEEDED/FAILED/MANUAL/CANCELLED` 为终态。",
                "`terminal_reason` 取值至少：`TASK_COMPLETED`、`USER_CANCELLED`。",
                "", "### 4.12 评测运行", "", "| 状态 | 说明 |", "|---|---|",
                "| PENDING | x |", "| RUNNING | x |", "| COMPLETED | x |",
                "| FAILED | x |", "| CANCELLED | x |"]

        # §6.4.1 / §6.4.2
        imp += ["", "## 6. 审批、确认与动作注册表", "", "### 6.4 动作注册表", "",
                "#### 6.4.1 高风险动作（APPROVAL）", "", "| action_type | 目标 |", "|---|---|"]
        for a in AP_ACTIONS:
            imp.append(f"| `{a}` | product |")
        imp += ["", "#### 6.4.2 中风险动作（CONFIRMATION）", "", "| action_type | 目标 |", "|---|---|"]
        for a in CONF_ACTIONS:
            imp.append(f"| `{a}` | product |")

        # §7.5.2 tools
        imp += ["", "## 7. Agent Harness 规范", "", "### 7.5 Tool Registry", "",
                "#### 7.5.2 工具目录（v1 必须实现）", "", "| 工具 | 处理器 |", "|---|---|"]
        for t in TOOLS:
            imp.append(f"| `{t}` | JAVA |")

        # §7.10 failure classification map
        imp += ["", "### 7.10 Guardrails 与失败处理", "",
                "失败分类至少：`INTENT_ERROR`、`TOOL_SELECTION`。", "",
                "| 失败分类 | 对应错误码 | 说明 |", "|---|---|---|",
                "| `INTENT_ERROR` | `VALIDATION_ERROR` | x |",
                "| `TOOL_SELECTION` | `TOOL_FAILED` | x |"]

        # §8 routes + §8.5 reset
        imp += ["", "## 8. Java API 规范", "", "### 8.4 运营 API", "",
                "#### 8.4.1 测试路由", "", "| 方法/路径 | 说明 | 权限 |", "|---|---|---|",
                "| `POST /api/ops/test` | x | y |",
                "| `GET /api/ops/test/{id}` | x | y |",
                "", "### 8.5 内部 API", "", "| 方法/路径 | 说明 | 认证 |", "|---|---|---|",
                "| `POST /api/agent/admin/reset` | x | 服务凭证 |"]
        # §9 routes
        imp += ["", "## 9. Python Agent API 规范", "", "### 9.2 Run 接口", "", "| 方法/路径 | 说明 |", "|---|---|",
                "| `POST /api/agent/runs` | x |",
                "", "### 9.3 知识库接口", "", "| 方法/路径 | 说明 |", "|---|---|",
                "| `GET /api/agent/knowledge/documents` | x |"]
        # tasks §19
        imp += ["", "## 19. 阶段 0：契约与骨架", "", "| ID | 任务 | 状态 |", "|---|---|---|",
                "| T24 | x | 未开始 |", "| T36 | x | 未开始 |"]
        self.write_text(self.root / IMP_NAME, "\n".join(imp) + "\n")

        # ---- shared contracts ----
        self.write_json("errors/error-codes.json", {
            "version": "2.1",
            "codes": [{"code": c, "group": "通用", "http_status": [400], "description": c} for c in CODES],
            "failure_category_mapping": [
                {"failure_category": "INTENT_ERROR", "error_codes": ["VALIDATION_ERROR"]},
                {"failure_category": "TOOL_SELECTION", "error_codes": ["TOOL_FAILED"]},
            ],
        })
        self.write_json("events/events.json", {
            "version": "2.1",
            "envelope_schema": {"type": "object", "properties": {k: {} for k in ENVELOPE_FIELDS}},
            "events": [{"event_type": e} for e in EVENTS],
        })
        actions = []
        for a in AP_ACTIONS:
            actions.append({
                "action_type": a, "mode": "APPROVAL", "required_roles": ["OPS"],
                "biz_type": "product", "human_direct_allowed": False,
                "params_schema": {"type": "object", "additionalProperties": False,
                                  "properties": {"product_id": {"type": "string"}}},
                "bindings": ["products.version"],
            })
        for a in CONF_ACTIONS:
            actions.append({
                "action_type": a, "mode": "CONFIRMATION", "required_roles": ["OPS"],
                "biz_type": "product", "human_direct_allowed": True,
                "params_schema": {"type": "object", "additionalProperties": False,
                                  "properties": {"product_id": {"type": "string"}}},
                "bindings": ["products.version"],
            })
        self.write_json("actions/action-registry.json", {"version": "2.1", "actions": actions, "direct_actions": []})
        self.write_json("config/config-defaults.json", {
            "version": "2.1",
            "keys": [{"key": k, "default": 1, "source_clause": "§1.11"} for k in CONFIG_KEYS],
        })

        # OpenAPI
        java_paths = {
            "/api/ops/test": {"post": {"operationId": "opTest", "responses": {"200": {"description": "ok"}}}},
            "/api/ops/test/{id}": {"get": {"operationId": "getTest", "responses": {"200": {"description": "ok"}}}},
        }
        py_paths = {
            "/api/agent/runs": {"post": {"operationId": "createRun", "responses": {"202": {"description": "ok"}}}},
            "/api/agent/knowledge/documents": {"get": {"operationId": "listDocs", "responses": {"200": {"description": "ok"}}}},
            "/api/agent/admin/reset": {"post": {"operationId": "reset", "responses": {"200": {"description": "ok"}}}},
        }
        self.write_json("openapi/shopops-java.json", {
            "openapi": "3.1.0", "info": {"title": "Java", "version": "2.1.0"}, "paths": java_paths,
            "components": {"schemas": {}},
        })
        self.write_json("openapi/agent-python.json", {
            "openapi": "3.1.0", "info": {"title": "Python", "version": "2.1.0"}, "paths": py_paths,
            "components": {"schemas": {}},
        })

        # 62 tools (one write-HITL example optional; all read is enough for pass)
        for t in TOOLS:
            self.write_json(f"tools/{t}.json", {
                "name": t, "version": "2.1", "description": "fixture",
                "handler": "JAVA", "access_type": "read", "risk_level": "low",
                "required_roles": ["OPS"], "hitl_mode": "NONE", "action_type": None,
                "timeout_ms": 5000,
                "retry_policy": {"mode": "READ_RETRY", "max_retries": 2, "backoff_ms": [200, 1000],
                                 "retry_on": ["TOOL_TIMEOUT"]},
                "idempotency_required": False, "error_types": ["VALIDATION_ERROR"],
                "input_schema": {"type": "object", "additionalProperties": False,
                                 "properties": {"product_id": {"type": "string"}}},
                "output_schema": {"type": "object", "additionalProperties": False,
                                  "properties": {"status": {"type": "string"}}},
            })

        # state machines
        biz_machines = {}
        for i in range(1, 11):
            biz_machines[f"m{i}"] = {
                "source_clause": f"§4.{i}",
                "states": [f"M{i}_A", f"M{i}_B"],
                "initial": [f"M{i}_A"],
                "terminal": [f"M{i}_B"],
                "transitions": [{"from": f"M{i}_A", "to": f"M{i}_B", "trigger": "t"}],
            }
        # Spec-only mode expects the 16 business machines defined by v2.1; extra
        # fixture machines reuse §4.1's source clause so default mode stays valid.
        for i in range(1, 7):
            biz_machines[f"extra_{i}"] = {
                "source_clause": "§4.1",
                "states": [f"EX{i}_A", f"EX{i}_B"],
                "initial": [f"EX{i}_A"],
                "terminal": [f"EX{i}_B"],
                "transitions": [{"from": f"EX{i}_A", "to": f"EX{i}_B", "trigger": "t"}],
            }
        self.write_json("state-machines/business-states.json", {"version": "2.1", "machines": biz_machines})
        self.write_json("state-machines/agent-states.json", {
            "version": "2.1",
            "machines": {
                "agent_run": {
                    "source_clause": "IMP §4.11",
                    "states": ["PENDING", "RUNNING", "SUCCEEDED", "FAILED", "MANUAL", "CANCELLED"],
                    "initial": ["PENDING"],
                    "terminal": ["SUCCEEDED", "FAILED", "MANUAL", "CANCELLED"],
                    "transitions": [
                        {"from": "PENDING", "to": "RUNNING"},
                        {"from": "RUNNING", "to": "SUCCEEDED"},
                        {"from": "RUNNING", "to": "FAILED"},
                        {"from": "RUNNING", "to": "MANUAL"},
                        {"from": "RUNNING", "to": "CANCELLED"},
                    ],
                    "illegal_transition_error": "STATE_CONFLICT",
                },
                "eval_run": {
                    "source_clause": "IMP §4.12",
                    "states": ["PENDING", "RUNNING", "COMPLETED", "FAILED", "CANCELLED"],
                    "initial": ["PENDING"],
                    "terminal": ["COMPLETED", "FAILED", "CANCELLED"],
                    "transitions": [
                        {"from": "PENDING", "to": "RUNNING"},
                        {"from": "RUNNING", "to": "COMPLETED"},
                    ],
                    "illegal_transition_error": "STATE_CONFLICT",
                },
            },
            "terminal_reasons": ["TASK_COMPLETED", "USER_CANCELLED"],
            "config_refs": ["cfg_a"],
        })

        # DDL
        self.write_text(self.spec / "db" / "shopops.draft.sql",
                        "CREATE TABLE `table_a` (`id` CHAR(36) PRIMARY KEY);\n"
                        "CREATE TABLE `table_b` (`id` CHAR(36) PRIMARY KEY);\n")
        self.write_text(self.spec / "db" / "shopops_agent.draft.sql",
                        "CREATE TABLE `agent_table_a` (`id` CHAR(36) PRIMARY KEY);\n"
                        "CREATE TABLE `agent_table_b` (`id` CHAR(36) PRIMARY KEY);\n")

        # acceptance matrices
        def write_csv(path, rows):
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open("w", encoding="utf-8", newline="") as f:
                w = csv.writer(f)
                w.writerow(CSV_HEADER)
                for r in rows:
                    w.writerow(r)

        module_rows = []
        for prefix in ("P", "I", "A", "C", "O", "M", "MK"):
            for i in range(1, 13):
                module_rows.append([f"{prefix}-{i:02d}", "PRD §3", "IMP §5", "table_a",
                                    "GET /api/mall/orders", "N/A", "Test", "T24", "fixture"])
        write_csv(self.spec / "acceptance-matrix" / "modules.csv", module_rows)
        global_rows = []
        for i in range(1, 16):
            note = "G-02a（T13–T18）; G-02b（T21/T24）" if i == 2 else "fixture"
            global_rows.append([f"G-{i:02d}", "PRD §6.1", "IMP §7", "table_a",
                                "POST /api/ops/test", "N/A", "Test", "T24", note])
        write_csv(self.spec / "acceptance-matrix" / "global.csv", global_rows)

        # 16 ADRs
        for i in range(1, 17):
            p = self.docs_adr / f"{i:04d}-fixture.md"
            p.write_text(
                f"# ADR {i:04d}: fixture\n\n## 状态\n\n已接受\n\n## 背景\n\nbg\n\n"
                "## 决策\n\ndecision\n\n## 被舍弃方案\n\nalt\n\n"
                "## 影响/关联契约与验收编号\n\nIMP §1; G-01\n\n",
                encoding="utf-8",
            )


def run_checker(root, *extra_args, docs_dir=None):
    docs = pathlib.Path(docs_dir) if docs_dir is not None else pathlib.Path(root)
    return subprocess.run(
        [sys.executable, str(SCRIPT), "--spec-dir", str(pathlib.Path(root) / "specs"),
         "--docs-dir", str(docs), *extra_args],
        capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60,
    )


def _ddl_table(name):
    return (
        f"CREATE TABLE `{name}` (\n"
        "  `id` CHAR(36) NOT NULL,\n"
        "  `created_at` DATETIME(3) NOT NULL,\n"
        "  `updated_at` DATETIME(3) NOT NULL,\n"
        "  PRIMARY KEY (`id`)\n"
        ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;\n"
    )


def expand_spec_only_ddl(fx):
    """Give the synthetic fixture the frozen 53/15 DDL table counts."""
    shop = "".join(_ddl_table(f"biz_table_{i:02d}") for i in range(1, 54))
    agent = "".join(_ddl_table(f"agent_table_{i:02d}") for i in range(1, 16))
    (fx.spec / "db" / "shopops.draft.sql").write_text(shop, encoding="utf-8")
    (fx.spec / "db" / "shopops_agent.draft.sql").write_text(agent, encoding="utf-8")


class CheckContractsGoldenTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.tmp.name)
        self.fx = Fixture(self.root)

    def tearDown(self):
        self.tmp.cleanup()

    def load_json(self, rel):
        return json.loads((self.fx.spec / rel).read_text(encoding="utf-8"))

    def save_json(self, rel, obj):
        p = self.fx.spec / rel
        p.write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8")

    def assert_fails(self, cid):
        proc = run_checker(self.root)
        self.assertNotEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        self.assertIn(f"[FAIL] {cid}", proc.stdout, proc.stdout)
        self.assertNotIn("Traceback", proc.stderr)
        self.assertNotIn("Traceback", proc.stdout)
        return proc

    def test_golden_fixture_all_pass(self):
        proc = run_checker(self.root)
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        self.assertIn("RESULT: PASS", proc.stdout)
        self.assertNotIn("[FAIL]", proc.stdout)
        self.assertIn("SUMMARY: subchecks=43", proc.stdout)

    def test_json_syntax_error_reported_without_crash(self):
        (self.fx.spec / "bad.json").write_text("{not json", encoding="utf-8")
        proc = self.assert_fails("a.1")
        self.assertIn("JSON 解析失败", proc.stdout)

    def test_unresolved_ref_fails(self):
        d = self.load_json("openapi/agent-python.json")
        d["components"]["schemas"]["Broken"] = {"$ref": "#/components/schemas/Missing"}
        self.save_json("openapi/agent-python.json", d)
        self.assert_fails("a.4")

    def test_missing_python_route_fails(self):
        d = self.load_json("openapi/agent-python.json")
        del d["paths"]["/api/agent/runs"]
        self.save_json("openapi/agent-python.json", d)
        self.assert_fails("b.2")

    def test_missing_java_route_fails(self):
        d = self.load_json("openapi/shopops-java.json")
        del d["paths"]["/api/ops/test"]
        self.save_json("openapi/shopops-java.json", d)
        self.assert_fails("b.1")

    def test_python_forbidden_path_prefix_fails(self):
        d = self.load_json("openapi/agent-python.json")
        d["paths"]["/api/ops/illegal"] = {"get": {"operationId": "bad", "responses": {}}}
        self.save_json("openapi/agent-python.json", d)
        self.assert_fails("b.3")

    def test_error_code_missing_or_extra(self):
        d = self.load_json("errors/error-codes.json")
        d["codes"].append({"code": "EXTRA_CODE", "group": "x", "http_status": [500], "description": "x"})
        self.save_json("errors/error-codes.json", d)
        self.assert_fails("c.1")

    def test_failure_class_missing(self):
        d = self.load_json("errors/error-codes.json")
        d["failure_category_mapping"] = d["failure_category_mapping"][:1]
        self.save_json("errors/error-codes.json", d)
        self.assert_fails("c.2")

    def test_failure_mapping_unknown_error_code(self):
        d = self.load_json("errors/error-codes.json")
        d["failure_category_mapping"][0]["error_codes"] = ["NOT_A_REAL_CODE"]
        self.save_json("errors/error-codes.json", d)
        self.assert_fails("c.3")

    def test_events_missing(self):
        d = self.load_json("events/events.json")
        d["events"] = d["events"][:1]
        self.save_json("events/events.json", d)
        self.assert_fails("d.1")

    def test_envelope_field_missing(self):
        d = self.load_json("events/events.json")
        del d["envelope_schema"]["properties"]["payload"]
        self.save_json("events/events.json", d)
        self.assert_fails("d.2")

    def test_action_missing(self):
        d = self.load_json("actions/action-registry.json")
        d["actions"] = d["actions"][:-1]
        self.save_json("actions/action-registry.json", d)
        self.assert_fails("e.1")

    def test_action_mode_mismatch(self):
        d = self.load_json("actions/action-registry.json")
        for a in d["actions"]:
            if a["mode"] == "APPROVAL":
                a["mode"] = "CONFIRMATION"
                a["human_direct_allowed"] = True
                break
        self.save_json("actions/action-registry.json", d)
        self.assert_fails("e.2")

    def test_action_human_direct_allowed_mismatch(self):
        d = self.load_json("actions/action-registry.json")
        d["actions"][0]["human_direct_allowed"] = True  # APPROVAL must be false
        self.save_json("actions/action-registry.json", d)
        self.assert_fails("e.3")

    def test_action_params_system_field(self):
        d = self.load_json("actions/action-registry.json")
        d["actions"][0]["params_schema"]["properties"]["store_id"] = {"type": "string"}
        self.save_json("actions/action-registry.json", d)
        self.assert_fails("e.4")

    def test_action_bindings_empty(self):
        d = self.load_json("actions/action-registry.json")
        d["actions"][0]["bindings"] = []
        self.save_json("actions/action-registry.json", d)
        self.assert_fails("e.5")

    def test_action_biz_type_invalid(self):
        d = self.load_json("actions/action-registry.json")
        d["actions"][0]["biz_type"] = "unknown_biz"
        self.save_json("actions/action-registry.json", d)
        self.assert_fails("e.6")

    def test_tool_count_or_name_mismatch(self):
        (self.fx.spec / "tools" / f"{TOOLS[0]}.json").unlink()
        self.assert_fails("f.1")

    def test_tool_required_field_missing(self):
        d = self.load_json(f"tools/{TOOLS[0]}.json")
        del d["timeout_ms"]
        self.save_json(f"tools/{TOOLS[0]}.json", d)
        self.assert_fails("f.2")

    def test_tool_hitl_action_missing(self):
        d = self.load_json(f"tools/{TOOLS[1]}.json")
        d["hitl_mode"] = "CONFIRMATION"
        d["action_type"] = "NOT_IN_REGISTRY"
        self.save_json(f"tools/{TOOLS[1]}.json", d)
        self.assert_fails("f.3")

    def test_tool_hitl_mode_mismatch(self):
        d = self.load_json(f"tools/{TOOLS[1]}.json")
        d["hitl_mode"] = "APPROVAL"
        d["action_type"] = CONF_ACTIONS[0]  # registry says CONFIRMATION
        self.save_json(f"tools/{TOOLS[1]}.json", d)
        self.assert_fails("f.3")

    def test_tool_input_system_field(self):
        d = self.load_json(f"tools/{TOOLS[0]}.json")
        d["input_schema"]["properties"]["store_id"] = {"type": "string"}
        self.save_json(f"tools/{TOOLS[0]}.json", d)
        self.assert_fails("f.4")

    def test_tool_additional_properties_true(self):
        d = self.load_json(f"tools/{TOOLS[0]}.json")
        d["input_schema"]["additionalProperties"] = True
        self.save_json(f"tools/{TOOLS[0]}.json", d)
        self.assert_fails("f.5")

    def test_write_tool_idempotency_false(self):
        d = self.load_json(f"tools/{TOOLS[0]}.json")
        d["access_type"] = "write"
        d["idempotency_required"] = False
        self.save_json(f"tools/{TOOLS[0]}.json", d)
        self.assert_fails("f.6")

    def test_tool_bad_error_type(self):
        d = self.load_json(f"tools/{TOOLS[0]}.json")
        d["error_types"].append("NOT_A_REAL_CODE")
        self.save_json(f"tools/{TOOLS[0]}.json", d)
        self.assert_fails("f.7")

    def test_agent_native_write_rejected(self):
        d = self.load_json(f"tools/{TOOLS[0]}.json")
        d["handler"] = "AGENT_NATIVE"
        d["access_type"] = "write"
        d["idempotency_required"] = True
        self.save_json(f"tools/{TOOLS[0]}.json", d)
        self.assert_fails("f.8")

    def test_state_machine_invalid_to_and_terminal_out_edge(self):
        b = self.load_json("state-machines/business-states.json")
        b["machines"]["m1"]["transitions"].append({"from": "M1_A", "to": "NO_SUCH_STATE"})
        self.save_json("state-machines/business-states.json", b)
        a = self.load_json("state-machines/agent-states.json")
        a["machines"]["agent_run"]["transitions"].append({"from": "SUCCEEDED", "to": "RUNNING"})
        self.save_json("state-machines/agent-states.json", a)
        proc = self.assert_fails("g.1")
        self.assertIn("[FAIL] g.3", proc.stdout)

    def test_agent_states_transition_mismatch(self):
        a = self.load_json("state-machines/agent-states.json")
        a["machines"]["agent_run"]["transitions"] = [
            t for t in a["machines"]["agent_run"]["transitions"]
            if not (t["from"] == "RUNNING" and t["to"] == "FAILED")
        ]
        self.save_json("state-machines/agent-states.json", a)
        self.assert_fails("g.3")

    def test_business_states_missing_state_vs_docs(self):
        b = self.load_json("state-machines/business-states.json")
        b["machines"]["m1"]["states"] = ["M1_A"]  # missing M1_B transition target
        b["machines"]["m1"]["transitions"] = []
        self.save_json("state-machines/business-states.json", b)
        self.assert_fails("g.1")

    def test_ddl_missing_table_and_cross_db_table(self):
        p = self.fx.spec / "db" / "shopops_agent.draft.sql"
        p.write_text("CREATE TABLE `agent_table_a` (`id` CHAR(36) PRIMARY KEY);\n"
                     "CREATE TABLE `table_a` (`id` CHAR(36) PRIMARY KEY);\n", encoding="utf-8")
        q = self.fx.spec / "db" / "shopops.draft.sql"
        q.write_text("CREATE TABLE `table_a` (`id` CHAR(36) PRIMARY KEY);\n", encoding="utf-8")
        proc = self.assert_fails("h.1")
        self.assertIn("[FAIL] h.2", proc.stdout)
        self.assertIn("[FAIL] h.3", proc.stdout)

    def test_config_key_missing_extra_and_unknown_ref(self):
        d = self.load_json("config/config-defaults.json")
        d["keys"] = [{"key": "cfg_a"}, {"key": "EXTRA_KEY"}]  # missing cfg_b, extra
        self.save_json("config/config-defaults.json", d)
        a = self.load_json("state-machines/agent-states.json")
        a["config_refs"] = ["cfg_a", "NO_SUCH_KEY"]
        self.save_json("state-machines/agent-states.json", a)
        proc = self.assert_fails("i.1")
        self.assertIn("[FAIL] i.2", proc.stdout)

    def test_acceptance_duplicate_row(self):
        p = self.fx.spec / "acceptance-matrix" / "global.csv"
        with p.open("a", encoding="utf-8", newline="") as f:
            f.write("G-01,PRD §6.1,IMP §7,table_a,POST /api/ops/test,N/A,Test,T24,dup\n")
        self.assert_fails("j.2")

    def test_acceptance_missing_row(self):
        p = self.fx.spec / "acceptance-matrix" / "global.csv"
        lines = p.read_text(encoding="utf-8").splitlines()
        lines = [ln for ln in lines if not ln.startswith("G-15,")]
        p.write_text("\n".join(lines) + "\n", encoding="utf-8")
        self.assert_fails("j.1")

    def test_acceptance_unresolvable_prd_id(self):
        p = self.fx.spec / "acceptance-matrix" / "global.csv"
        text = p.read_text(encoding="utf-8").replace("G-15,", "Z-99,", 1)
        p.write_text(text, encoding="utf-8")
        proc = self.assert_fails("j.1")
        self.assertIn("[FAIL] j.3", proc.stdout)

    def test_acceptance_unknown_task_id(self):
        p = self.fx.spec / "acceptance-matrix" / "global.csv"
        text = p.read_text(encoding="utf-8").replace(",T24,fixture", ",T99,fixture", 1)
        p.write_text(text, encoding="utf-8")
        self.assert_fails("j.4")

    def test_acceptance_empty_cell(self):
        p = self.fx.spec / "acceptance-matrix" / "global.csv"
        lines = p.read_text(encoding="utf-8").splitlines()
        for i, ln in enumerate(lines):
            if ln.startswith("G-05,"):
                parts = ln.split(",")
                parts[2] = ""
                lines[i] = ",".join(parts)
                break
        p.write_text("\n".join(lines) + "\n", encoding="utf-8")
        self.assert_fails("j.5")

    def test_acceptance_overlap_between_modules_and_global(self):
        p = self.fx.spec / "acceptance-matrix" / "modules.csv"
        with p.open("a", encoding="utf-8", newline="") as f:
            f.write("G-01,PRD §6.1,IMP §7,table_a,POST /api/ops/test,N/A,Test,T24,overlap\n")
        self.assert_fails("j.6")

    def test_adr_duplicate_number(self):
        shutil.copyfile(self.fx.docs_adr / "0001-fixture.md", self.fx.docs_adr / "0001-copy.md")
        self.assert_fails("k.1")

    def test_adr_missing_number(self):
        (self.fx.docs_adr / "0016-fixture.md").unlink()
        self.assert_fails("k.1")

    def test_adr_missing_sections(self):
        p = self.fx.docs_adr / "0001-fixture.md"
        p.write_text("# ADR 0001\n\n只有标题\n", encoding="utf-8")
        self.assert_fails("k.2")

    def test_missing_a_files_reports_fail_not_crash(self):
        for rel in [
            "openapi/shopops-java.json",
            "errors/error-codes.json",
            "events/events.json",
            "actions/action-registry.json",
            "config/config-defaults.json",
            "state-machines/business-states.json",
            "db/shopops.draft.sql",
            "acceptance-matrix/modules.csv",
        ]:
            (self.fx.spec / rel).unlink()
        for i in range(1, 9):
            for p in self.fx.docs_adr.glob(f"{i:04d}-*.md"):
                p.unlink()
        proc = run_checker(self.root)
        self.assertEqual(proc.returncode, 1, proc.stdout + proc.stderr)
        self.assertNotIn("Traceback", proc.stderr)
        self.assertNotIn("Traceback", proc.stdout)
        self.assertIn("[FAIL] b.1", proc.stdout)
        self.assertIn("[FAIL] c.1", proc.stdout)
        self.assertIn("[FAIL] d.1", proc.stdout)
        self.assertIn("[FAIL] e.1", proc.stdout)
        self.assertIn("[FAIL] g.1", proc.stdout)
        self.assertIn("[FAIL] h.1", proc.stdout)
        self.assertIn("[FAIL] i.1", proc.stdout)
        self.assertIn("[FAIL] j.1", proc.stdout)
        self.assertIn("[FAIL] k.1", proc.stdout)
        self.assertIn("missing", proc.stdout)


class CheckContractsSpecOnlyTest(unittest.TestCase):
    """Public CI mode: no internal PRD/IMP documents required."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.tmp.name)
        self.fx = Fixture(self.root)
        expand_spec_only_ddl(self.fx)
        self.empty_docs = self.root / "empty_docs"
        self.empty_docs.mkdir()

    def tearDown(self):
        self.tmp.cleanup()

    def load_json(self, rel):
        return json.loads((self.fx.spec / rel).read_text(encoding="utf-8"))

    def save_json(self, rel, obj):
        p = self.fx.spec / rel
        p.write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8")

    def run_spec_only(self, docs_dir=None):
        return run_checker(
            self.root,
            "--spec-only",
            docs_dir=docs_dir if docs_dir is not None else self.empty_docs,
        )

    def assert_spec_fails(self, cid, docs_dir=None):
        proc = self.run_spec_only(docs_dir)
        self.assertNotEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        self.assertIn(f"[FAIL] {cid}", proc.stdout, proc.stdout)
        self.assertNotIn("Traceback", proc.stderr)
        self.assertNotIn("Traceback", proc.stdout)
        return proc

    def test_spec_only_passes_without_prd_imp_documents(self):
        proc = self.run_spec_only(self.empty_docs)
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        self.assertIn("RESULT: PASS", proc.stdout)
        self.assertNotIn("[FAIL]", proc.stdout)
        self.assertNotIn("missing document", proc.stdout)
        self.assertIn("[PASS] k.1 ADR 编号唯一且 0001–0016 齐全（16 篇）", proc.stdout)

    def test_spec_only_tool_system_field_fails(self):
        d = self.load_json(f"tools/{TOOLS[0]}.json")
        d["input_schema"]["properties"]["store_id"] = {"type": "string"}
        self.save_json(f"tools/{TOOLS[0]}.json", d)
        self.assert_spec_fails("f.4")

    def test_spec_only_action_mode_mismatch_fails(self):
        d = self.load_json("actions/action-registry.json")
        for a in d["actions"]:
            if a["mode"] == "APPROVAL":
                a["mode"] = "CONFIRMATION"
                a["human_direct_allowed"] = True
                break
        self.save_json("actions/action-registry.json", d)
        self.assert_spec_fails("e.2")

    def test_spec_only_ddl_cross_database_table_fails(self):
        p = self.fx.spec / "db" / "shopops_agent.draft.sql"
        text = p.read_text(encoding="utf-8").replace("agent_table_01", "biz_table_01", 1)
        p.write_text(text, encoding="utf-8")
        proc = self.assert_spec_fails("h.3")
        self.assertIn("[PASS] h.1", proc.stdout)
        self.assertIn("[PASS] h.2", proc.stdout)

    def test_spec_only_ddl_missing_updated_at_fails(self):
        p = self.fx.spec / "db" / "shopops.draft.sql"
        text = p.read_text(encoding="utf-8").replace("  `updated_at` DATETIME(3) NOT NULL,\n", "", 1)
        p.write_text(text, encoding="utf-8")
        self.assert_spec_fails("h.1")

    def test_spec_only_matrix_duplicate_fails(self):
        p = self.fx.spec / "acceptance-matrix" / "global.csv"
        with p.open("a", encoding="utf-8", newline="") as f:
            f.write("G-01,PRD §6.1,IMP §7,table_a,POST /api/ops/test,N/A,Test,T24,dup\n")
        self.assert_spec_fails("j.3")

    def test_spec_only_missing_adr_fails_with_fixture_docs(self):
        (self.fx.docs_adr / "0016-fixture.md").unlink()
        self.assert_spec_fails("k.1", docs_dir=self.root)

    def test_spec_only_config_duplicate_key_fails(self):
        d = self.load_json("config/config-defaults.json")
        d["keys"].append({"key": "cfg_a", "default": 2, "source_clause": "§1.11"})
        self.save_json("config/config-defaults.json", d)
        self.assert_spec_fails("i.1")


if __name__ == "__main__":
    unittest.main()