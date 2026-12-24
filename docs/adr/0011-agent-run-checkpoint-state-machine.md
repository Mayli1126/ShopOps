# ADR 0011：长任务状态由 Harness 持久化，LangGraph 仅作单步编排

## 状态

已接受

## 背景

Agent 任务会等待人工审批/确认、等待业务事件或经历服务重启；若把长任务事实状态交给编排库或模型上下文，恢复时无法校验审批有效性、业务版本与幂等副作用。

## 决策

`agent_run` 的 11 个状态与 27 条迁移由 Harness 持久化在 `agent_runs`，每次状态转换递增 `agent_checkpoints.version` 并写 `agent_run_events.seq`；等待审批/确认/事件不占用模型调用。恢复前重新校验 Run 非终态、用户/店铺授权、委托令牌、审批状态/参数哈希/业务版本、目标业务对象状态与 checkpoint 最新性。支持 `VERIFYING→RUNNING` 重规划与 `VERIFYING→WAITING_EVENT` 复检，次数与步数、Token、成本、HITL 提案数等共享配置预算；超限进入 `FAILED/MANUAL` 并写 `terminal_reason`。等待/取消/重启恢复均需幂等且不可重复副作用。

## 被舍弃方案

依赖 LangGraph 内置 Checkpoint 作为长任务事实存储；把 Run 状态保存在进程内存；允许恢复时跳过审批与业务版本校验；以模型自述判定任务成功。

## 影响/关联契约与验收编号

关联 IMP §4.11、§4.12、§7.2、§7.7、§9.2；PRD §1.2、§3.10.1；验收 G-02b、G-07、G-08；任务 T21、T24；修订决策记录 G-02 拆分。
