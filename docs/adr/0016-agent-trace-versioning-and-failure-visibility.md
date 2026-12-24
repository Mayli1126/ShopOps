# ADR 0016：Agent 运行必须持久化脱敏 Trace、版本与失败分类，不以模型自述作为完成证据

## 状态

已接受

## 背景

Agent 行为涉及多步模型调用、工具、审批等待与恢复；若只记录最终回复，无法定位失败阶段、证明审批与校验链路，也无法复现评测结果或防止 PII/密钥泄露。

## 决策

一次运行以 `run_id`/`trace_id` 贯穿 Python、Java、MQ 与前端；`agent_runs` 记录模型/Prompt/Harness 版本、状态、Token/成本与终态原因，`agent_model_calls`/`agent_tool_calls` 记录每次调用（参数与结果脱敏，不存完整 Prompt/密钥/未脱敏 PII），`agent_run_events` 支持 SSE 回放，`agent_checkpoints` 记录恢复状态。所有失败落稳定错误码与 §7.10 失败分类、`terminal_reason` 和 Trace，返回用户可理解提示而不暴露堆栈。任务成功由业务最终状态与确定性 Verifier 判定；`SUCCEEDED` 仅表示生命周期完成。Trace/审计/业务日志分开存储并统一 `trace_id`，审计不可通过公开 API 修改/删除。

## 被舍弃方案

只在应用日志中记录模型输出；保存完整 Prompt、完整 JWT、支付密钥或未脱敏个人信息；以 `agent_runs.status=SUCCEEDED` 或模型自评当作业务验收通过；把等待审批时长计入模型耗时或作为唯一监控入口。

## 影响/关联契约与验收编号

关联 IMP §7.2、§7.10、§11.1-§11.4、§9.2；PRD §3.13；验收 G-07、G-08、G-09、G-12、G-13；任务 T21、T24、T26、T31、T32。
