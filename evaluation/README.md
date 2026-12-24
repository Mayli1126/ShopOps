# evaluation/ — 评测资产目录

本目录只保存评测相关资产，不放置业务实现代码。由 T30–T32 使用。

## 目录约定

| 子目录 | 内容 |
|---|---|
| `datasets/` | 150 条评测数据集（六类各 25 条，100 dev + 50 holdout）、Case JSON/fixture 描述 |
| `rubrics/` | 开放文本 LLM-as-a-Judge Rubric、人工抽检记录模板 |
| `configs/` | 评测运行配置、模型/Prompt/Harness 版本、repeat 与门禁配置 |
| `reports/` | 版本化评测报告/汇总产物（运行产物按需忽略或归档） |

## 边界

- 业务代码/业务状态机/Java Verifier 实现属于 `backend-java/`（其中 Java 评测 fixture/Verifier 位于独立 `evalfixture` 模块，不混业务模块）。
- Python 评测编排、审批脚本与指标聚合属于 `agent-python/` 的 eval 模块。
- 跨服务的 contract/e2e/concurrency/fault/load 测试属于仓库顶层 `tests/`。
- 本目录当前仅为 T01 骨架（README + `.gitkeep`），不包含任何评测用例或运行实现；T30–T32 按契约填充。
