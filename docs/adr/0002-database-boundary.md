# 0002. 两库两账号与身份边界

- 状态：已接受
- 日期：2026-12-24

## 背景

Agent 不得直接访问业务数据库，但业务写入又必须由 Java 最终校验。若两服务共用一个数据库账号，边界只能靠代码自觉；若 Java 反向读取 Agent 库，又会产生跨库耦合。需要从数据库权限和服务身份两层隔离。

## 决策

采用 **两个逻辑库、两个数据库账号**：

- `shopops` 归 Java 所有，包含业务、审批、审计、评测夹具相关事实；Java 使用独立账号。
- `shopops_agent` 归 Python 所有，包含 Agent 运行、模型/工具调用、Checkpoint、记忆、知识文档/分块、评测数据集与结果；Python 使用独立账号。
- 跨库只传字符串 ID，不建跨库外键，不做跨库事务；通过事件/内部 HTTP 协作。
- Java 不访问 `shopops_agent`，Python 不访问 `shopops`；所有 Agent 业务读写经 `POST /api/internal/tools/invoke`。
- 内部身份采用**服务凭证 + 运行级委托令牌**：`X-Service-Token` 证明服务身份；`Authorization: Bearer <run-delegation-jwt>` 限定 `user_id/store_id/run_id/scope=tool:invoke`；委托令牌加密存储在 `agent_run_credentials`，不进入模型上下文/日志/前端。
- 用户 JWT 使用 RS256；Python 通过 Java JWKS 校验签名/有效期，店铺角色通过 `POST /api/internal/authz/check` 校验（可短缓存，但 Java 工具调用仍逐次最终校验）。
- `/api/internal/**` 仅服务网段可见；Nginx 配置 `deny all` 白名单。

## 被舍弃方案

- **单库单账号共享**：Agent 理论上可读写所有业务表，无法满足 G-06 与安全基线。
- **Python 直连业务库只读 SQL**：绕过工具治理、角色校验与审计；v1 明确不引入 Text-to-SQL 业务查询。
- **模型参数传 `user_id`/`store_id`/`approval_id`/`idempotency_key`**：可伪造身份与审批，违背系统字段服务端注入原则。
- **长期把店铺角色放进访问 JWT**：角色变更不能实时生效，撤权滞后。

## 影响 / 关联契约与验收编号

- 契约：PRD §1.5、§2.2、§4.1、§5.1；实施文档 §2.2、§2.3、§2.4、§5.1、§8.5、§14.2、§14.3；D9、D11、D12。
- 验收：G-03（权限隔离）、G-06（Agent 边界）、G-15（安全基线）、I-11/A-11/C-11/O-11/M-11（隔离子句）。
