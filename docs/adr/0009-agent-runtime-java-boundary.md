# ADR 0009：Agent 运行时与 Java 业务边界分离，内部工具采用运行级委托令牌

## 状态

已接受

## 背景

拆分 Java 业务后端与 Python Agent Harness 后，若 Agent 持有业务库账号或由模型传身份字段，将无法保证跨店隔离、审批归属与审计可追溯；需要从权限和令牌层面固定信任边界。

## 决策

Python Agent 只拥有 `shopops_agent` 库权限，不访问 `shopops` 业务库；所有业务读写经 Java 内部工具接口 `POST /api/internal/tools/invoke`。内部调用必须同时携带服务凭证 `X-Service-Token` 与运行级委托 JWT（`sub/store_id/run_id/scope=jti/exp`），并带 `X-Agent-Run-Id`、`X-Trace-Id`。Java 每次调用重新校验令牌、成员关系、工具权限、状态与审批；`user_id/store_id/run_id/approval_id/idempotency_key` 等系统字段由服务端注入，模型参数不可包含或覆盖。委托令牌加密存 `agent_run_credentials`，不写日志/Prompt/响应。

## 被舍弃方案

共享 `shopops` 数据库账号并以约定避免越权；让模型在工具参数中传 `store_id/user_id/approval_id`；仅靠前端或 Python 侧角色预检代替 Java 最终校验。

## 影响/关联契约与验收编号

关联 IMP §2.2、§2.3.4、§2.4、§7.5、§14.3；PRD §1.5、§3.10.2；验收 G-03、G-06、G-15；任务 T20、T24。
