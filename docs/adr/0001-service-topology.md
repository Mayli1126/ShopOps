# 0001. 服务形态：Java 模块化单体 + Python Agent Harness

- 状态：已接受
- 日期：2026-12-24

## 背景

ShopOps 同时包含强事务的电商交易/运营后端与受控 Agent Harness。业务侧需要商品、库存、订单、支付、售后、营销、审批和审计共享事务与状态机；Agent 侧需要独立演进上下文、工具治理、Checkpoint、RAG 和评测。需要在“边界清晰”与“不过早拆分”之间取舍。

## 决策

采用 **Java 21 + Spring Boot 3 模块化单体**承载业务事务、审批执行、领域状态机与内部工具接口；采用 **Python 3.11+ FastAPI Agent Harness** 承载 Run 编排、Tool Gateway、Context/Memory、Model Gateway、RAG、Trace 与 Evaluation。Java 与 Python 通过内部 HTTP + RabbitMQ 事件协作。前端为 React + TypeScript。

- Java 模块边界按实施文档 §2.7 划分（auth、store、catalog、inventory、order、payment、logistics、aftersales、promotion、ad、support、anomaly、approval、audit、internal、evalfixture）。
- Python 不执行业务写事务，不直接访问 `shopops` 业务库。
- 部署以 Docker Compose core profile 提供 Java、Python、MySQL、Redis、RabbitMQ、Qdrant、Nginx、Frontend；observability profile 追加 Prometheus/Grafana。

## 被舍弃方案

- **全量微服务拆分**：商品/库存/订单/支付/营销等独立服务与独立数据库；前期事务、一致性和本地部署复杂度过高，面试演示与故障排查成本大。
- **单一语言一体化（仅 Java 或仅 Python）**：与既定技术栈和岗位能力展示不符，Agent 生态与业务事务生态都受限。
- **Java 直接封装全部 Agent 逻辑**：缺少独立 Harness 边界，工具治理、评测和长任务恢复难以按契约验证。

## 影响 / 关联契约与验收编号

- 契约：PRD §4.1、§4.2；实施文档 §2.1、§2.7、§8、§9、§15.1；状态机 `business-states.json` 与 `agent-states.json` 的边界。
- 验收：G-06（Agent 边界）、G-08（可观测）、G-14（部署）；各模块 `*-12` 评测在独立 Harness 中执行。
