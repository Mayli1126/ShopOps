# ADR 0015：工具统一注册与网关注入系统字段，高风险动作只经 Action Registry 闸门

## 状态

已接受

## 背景

若每个工具各自处理身份、权限、幂等与审批，容易出现模型伪造 `store_id/approval_id/idempotency_key`、写工具绕过审批或 Python 预检替代 Java 最终校验；参数与动作契约也会漂移。

## 决策

所有模型可见工具在 `specs/tools/*.json` 注册名称、Schema、`handler`（`JAVA`/`AGENT_NATIVE`）、`access_type`、`risk_level`、`required_roles`、`hitl_mode`、`action_type`、超时、重试、幂等与错误类型；`input_schema` 只含业务参数，禁止任何系统字段，`additionalProperties:false`。工具调用由 Tool Gateway 校验参数并生成 `run_id+step_id+tool_name+canonical_args_hash` 幂等键；Java 以委托令牌解析身份并做最终权限/状态校验。写步骤按 Action Registry 分为 `APPROVAL`（15）或 `CONFIRMATION`（14），HITL 工具只创建提案返回 `WAITING_HUMAN`，不直接执行；`AGENT_NATIVE` 只允许只读/计算。业务版本/哈希字段由 Java 预钩子注入 Action 参数并参与哈希（D13），模型不强制传版本。

## 被舍弃方案

允许模型传 `approval_id` 后直接调用写工具；为每个工具写独立权限/审批逻辑；在 Python 侧做最终业务权限判断；将 `AGENT_NATIVE` 工具用于写业务实体；在工具 Schema 中新增系统字段或强制模型传预钩子字段。

## 影响/关联契约与验收编号

关联 IMP §1.7、§2.4、§6.1-§6.4、§7.5、§7.6；PRD §3.9、§3.10；验收 G-04、G-06、G-12、G-15；任务 T20、T24；修订决策记录 D1、D10、D13。
