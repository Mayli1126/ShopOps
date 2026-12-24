# ADR 0010：Model Gateway 主备故障转移、结构化输出与 Fake/真实模型切换

## 状态

已接受

## 背景

Agent 的模型调用是外部依赖，存在超时、5xx、不可用、输出不符合结构化契约以及成本不可控等风险。若在业务代码或 Prompt 中散落模型配置、超时、重试与解析逻辑，会导致：
- 失败不可见或错误码不统一（`MODEL_FAILED` / `MODEL_TIMEOUT` / `MODEL_FORMAT` 混用）；
- Prompt、模型版本与 Token/成本无法随 Run 和评测复现；
- CI 依赖真实模型导致不稳定、不可控成本或泄露密钥；
- 在主模型故障时任务无兜底，或引入超出 v1 范围的“智能多模型路由”。

## 决策

1. **配置与边界**：Model Gateway 通过 OpenAI 兼容接口调用模型；配置来自环境变量 `MODEL_BASE_URL`、`MODEL_API_KEY`、`MODEL_NAME`、`FALLBACK_MODEL_NAME`、`MODEL_TIMEOUT_SECONDS`、`MODEL_MAX_RETRIES`（§15.2）。密钥只来自环境/Secret，不入库、不进日志、不进入前端或 Prompt。
2. **只做主备故障转移**：主模型超时、不可用或 5xx 时按配置切换备用模型；**v1 不实现按任务自动选模型、智能多模型路由或模型评分路由**，该能力仅保留扩展点（§7.7、§17）。
3. **结构化输出**：使用 JSON Schema/Pydantic 校验模型输出；校验失败只允许有限次格式修复，超过阈值失败并记录稳定错误码 `MODEL_FORMAT`（§1.6、§7.10），不得笼统记为 `MODEL_FAILED`。
4. **调用记录与版本**：每次模型调用记录 provider、model、purpose、step、prompt_version、input/output tokens、cost、latency、status、error；**不把完整 Prompt、密钥或未脱敏 PII 写入业务日志/Trace**。Prompt 文件版本化，系统 Prompt/Rubric 的哈希随 Run 与评测记录（§7.7、§11.2）。
5. **预算与循环检测归 Harness**：Token/成本/步数/工具调用数/活跃时长/最长生命周期上限全部来自 §1.11 配置键（`agent_max_steps`、`agent_max_tool_calls`、`agent_max_tokens`、`agent_max_cost_microcents`、`agent_active_timeout_seconds`、`agent_max_run_hours`），不得硬编码；超限终止或转人工并写入 `terminal_reason`（`BUDGET_EXCEEDED` / `TIMEOUT`）。同一工具名 + 相同规范化参数连续调用达到 `agent_loop_detection_threshold` 次时，由 Harness 侧参数哈希判定并终止或转人工，`terminal_reason=LOOP_DETECTED`，不得依赖 Prompt 提示模型“不要重复”。
6. **Fake/真实模型切换**：测试与 CI 使用确定性 `FakeModelProvider`，必须能触发工具调用、结构化输出和失败模式；真实模型只在评测/演示 profile 使用，不能把 Fake 模型结果当真实能力指标（§15.2、§15.4）。真实模型评测不作为每次 PR 必跑，可手动/nightly 运行并归档结果；PR 用 Fake 模型验证工具/状态逻辑。无真实模型 key 时演示需明确配置本地兼容模型或真实模型，不得伪造指标。
7. **失败可见与安全边界**：模型超时/格式失败/服务失败写入 Run 事件与 Trace，并映射到 §7.10 失败分类（`MODEL_TIMEOUT`、`MODEL_FORMAT` 等）；不把堆栈或内部 Prompt 返回给模型/用户。不得在业务数据库事务内调用 LLM 或外部网络（§1.8）；模型调用前后与业务状态分离，失败重试不得绕过审批或幂等规则。

## 被舍弃方案

- 在 v1 实现按任务自动选择模型或“智能多模型路由”；
- 直接把模型提供商 SDK、超时与重试逻辑散落在业务/工作流代码中；
- 只用主模型、不做超时/备用故障转移；
- 把结构化输出解析失败一律归为 `MODEL_FAILED`，或不限制格式修复次数；
- 将完整 Prompt、完整密钥或 Token 写入日志、Trace 或数据库；
- 在 CI/PR 中依赖真实模型和真实密钥运行；
- 将 Fake Model 的输出当作真实能力指标用于 README、简历或验收报告；
- 用 Prompt 约束代替 Harness 侧的 Token/成本/循环检测；
- 在 v1 引入 SFT/DPO/奖励模型训练或多模型评分路由（仅保留扩展点）。

## 影响/关联契约与验收编号

- 关联实施文档：§7.7（Model Gateway）、§15.2（环境变量与 Fake/真实切换）、§15.4（CI/CD 与评测）、§7.10（失败分类与错误码映射）、§17（ADR 摘要）、§1.6（`MODEL_FAILED`/`MODEL_TIMEOUT`/`MODEL_FORMAT`）、§1.11（预算/超时配置键）、§1.8（事务内禁止外部调用）。
- 关联 PRD：§1.2（多模型路由仅保留扩展点、主备故障转移）、§4.2（技术栈模型）、§7（对外表述边界）。
- 关联验收编号：G-07（失败可见）、G-12（Agent 评测版本/成本/延迟报告）、G-14（部署配置可启动）、G-15（安全基线：密钥不入库、不进日志）；涉及任务 T22（Model Gateway）、T21/T24（Harness 预算与失败处理）、T29（故障/负载测试）、T32（评测报告与门禁）、T33（部署文档）。
