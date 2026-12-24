# tests/ — 跨服务测试目录

本目录用于跨服务的 contract / e2e / concurrency / fault / load 测试，不放业务实现代码。

## 目录约定

| 子目录 | 内容 |
|---|---|
| `contract/` | 跨服务/跨语言契约测试（OpenAPI、Tool Catalog、事件、错误码、前端 API 类型等） |
| `e2e/` | 跨 Java/Python/前端/中间件的端到端测试（消费者下单到退款、审批、Agent 恢复等） |
| `concurrency/` | 跨服务并发测试（库存、秒杀、限购、优惠券、重复回调/审批等） |
| `fault/` | 故障测试（服务重启、Redis 清空/不可用、MQ 重复/积压、工具/模型超时、回调重放等） |
| `load/` | 压测脚本与基线配置（k6/等价工具） |

## 边界

- 各模块单元/集成测试仍放在各自模块内：
  - Java：`backend-java/src/test`
  - Python：`agent-python/tests`
  - 前端：`frontend/` 内测试
- 评测资产（150 条数据集、Rubric、评测配置/报告）属于 `evaluation/`，不得放入本目录。
- `scripts/tests/` 是 T00 契约检查脚本自测（已冻结），不迁移到本目录。
- 本目录当前仅为 T01 骨架（README + `.gitkeep`），不含测试实现；后续按 T20/T28/T29 等任务填充。
