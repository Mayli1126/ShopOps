# 0003. 审批两阶段落库与审批唯一闸门

- 状态：已接受
- 日期：2026-12-24

## 背景

高风险动作必须由 `ApprovalRequest` 统一管理，审批通过后由 Java 领域服务在事务内执行。若把审批终态与业务事务放在同一个事务，业务回滚会把失败原因/事件一并回滚，无法满足 §5.10 不变量 7；若允许模型传 `approval_id` 再次调用写工具，又会产生伪造、重复执行和审批归属混乱。

## 决策

1. **ApprovalRequest 是高风险/中风险动作唯一闸门**。Agent 只做提案、暂停、恢复和结果验证；领域执行器负责执行与消费审批。
2. **两阶段落库**：
   - 阶段一（业务事务）：executor 在同一事务内锁审批单、校验 `status=APPROVED`、未过期、`params_hash`、业务版本/状态，执行业务动作，写审计/流水/业务 Outbox，置 `EXECUTED` 并写 `consumed_at`；任何失败整体回滚，审批未被消费。
   - 阶段二（独立事务，仅阶段一回滚后）：按 `WHERE id=? AND status='APPROVED' AND version=?` CAS 更新审批单；同一事务写终态或重试计数、`approval_events`、审计、`approval.execution_failed` Outbox，并按 pending 对象语义回写失败/取消/草稿态。
3. **可重试失败**保持 `APPROVED`，按 `approval_execution_max_retries`/`approval_execution_backoff_seconds` 重试，只写 `approval_events(EXECUTION_RETRY_SCHEDULED)` 与审计，不新增 Outbox 事件（D7）；重试耗尽或非重试失败才置 `EXECUTION_FAILED`。
4. **是否已消费唯一判据**：`consumed_at IS NOT NULL AND status='EXECUTED'`；其他终态一律不写 `consumed_at`（D2）。
5. `approval_requests.version BIGINT NOT NULL DEFAULT 0` 用于阶段二 CAS（D2）。
6. 人类直接操作中风险动作（CONFIRMATION 清单）时，其显式领域 API 操作即确认；Agent 发起同名动作必须走确认单；他人代提经 `POST /api/ops/actions`（approval_mode=CONFIRMATION）。

## 被舍弃方案

- **业务事务与审批终态同事务**：回滚后无法留下失败审计与事件，违反不变量 7。
- **模型传 `approval_id` 再调用写工具执行**：可伪造/复用/重复执行，审批归属不可控。
- **审批人原地修改参数后批准**：破坏参数哈希与一次性执行；只允许批准/拒绝/要求修改。
- **审批执行失败即无条件回滚为 APPROVED 不记录**：失败不可见，无法重试与排障。

## 影响 / 关联契约与验收编号

- 契约：PRD §3.9；实施文档 §4.10、§5.10 不变量 7、§6.1、§6.2、§6.3、§6.4；`action-registry.json` 的 `executor`、`pending_object_state`、`bindings`；`business-states.json` 的 `approval`；决策记录 D2/D7/D13。
- 验收：G-04（审批安全）、G-05（幂等）、G-07（失败可见）；P-05/P-07/P-10、A-07/A-09、MK-01/MK-07 等审批执行相关用例。
