# ShopOps Agent Harness（agent-python）

T20–T23 已实现：62 工具 Registry/Gateway、Java 内部委托/工具客户端、Run/Checkpoint/Wait/Cancel/Resume/SSE/Trace API、
DB-lease Worker、Scheduler、RabbitMQ 消费、Context/Policy/Memory 基线、OpenAI-compatible Model Gateway，
以及知识文档管理 API、BM25+Qdrant 混合检索/RRF/Rerank、T19 50 篇 GLOBAL 种子幂等导入与真实 RAG native 工具。
T24 Python 已实现：动态 Skill 注入（7 个 manifest + 角色/域/MCP scope 收敛）、客服三路意图识别（9 类/多意图/实体/阈值分流/LLM few-shot）、
六类业务工作流（客服 + 商品/库存/广告/异常/营销，均含 Skill 白名单、ModelGateway 结构化分析、工具轨迹/Checkpoint、
CONFIRMATION/APPROVAL 等待与读工具恢复验证）与补强后的 P1 MCP Server façade（确定性幂等、Run/Credential/ToolCall 持久化、
HITL Approval 关联真实 Run、续传/取消最小闭环）。
T25 多 Agent 受控协作已实现：SINGLE/MULTI 混合路由（规则预路由 + 门控结构化分类器，`AGENT_MULTI_ENABLED` 默认开启）、
主管 Agent + 六类只读专家（商品/库存/广告/客服/订单/营销）+ 只读审核 Agent、父子 Run/Trace/预算汇总、冲突优先级处理与主管统一 HITL 审批。
T30 Python 评测编排最小骨架已实现（cases 导入/查询、eval runs/results/report/cancel、Java internal eval 客户端与现有 Agent Run 路径串联；150 条数据集与完整指标待后续任务）。

## 目录结构

```text
app/
  api/                 HTTP 路由、异常处理、鉴权依赖
  core/                配置、错误码、UUIDv7、JWT/JWKS、内部服务凭证
  observability/       JSON 日志、脱敏、上下文、middleware
  schemas/             统一 success/error envelope
  db/                  引擎/会话、DeclarativeBase
  model_gateway/       Provider 契约、Fake / OpenAI-compatible Provider、格式修复 Gateway
  rag/                 知识 Service、分块/BM25/RRF/改写、Embedding/Reranker（fake/local）、Qdrant/内存向量存储、seed 导入
  skills/              SkillManifest/SkillRegistry/SkillResolver（customer_service + 6 个基础 manifest）
  intent/              9 类客服意图：规则/向量样例/LLM few-shot 融合、实体抽取、阈值分流
  workflows/           可注册 workflow（customer_service + 五类业务域 + general 回退 + MCP 续传最小处理）
  mcp/                 MCP Server façade（JSON-RPC tools/list、tools/call，Streamable HTTP/SSE 响应）
  tools/               62 工具 Registry、Tool Gateway（支持 allowed_tools/skill 收敛）、Java 内部客户端、AGENT_NATIVE 处理器
  policy/              role/schema/系统字段预检与 §7.10 失败分类
  runtime/             Run Service、状态机、事件/Checkpoint、Worker、Scheduler、Event Consumer、凭据加密
  context/ memory/     分层上下文裁剪与 agent_memories 服务
  models/              15 张 shopops_agent 表 ORM（不替代 Alembic DDL）
migrations/            Alembic V1（shopops_agent 15 张表）
tests/                 单元测试 + MySQL/RabbitMQ/Testcontainers 集成测试
```

## 本地环境与启动

要求 Python 3.12；本地不需要安装 MySQL/Redis/RabbitMQ/Qdrant，迁移测试使用 Docker 启动一次性
MySQL 8，或通过 `SHOPOPS_TEST_MYSQL_URL` 指向外部空测试库。

```bash
cd agent-python
python -m venv .venv
# Windows: .venv\Scripts\python.exe
# Linux/macOS: .venv/bin/python
python -m pip install -e ".[dev]"

# 运行测试（含 Alembic 空库迁移测试）
python -m pytest -q

# 手工迁移（需提供 SHOPOPS_AGENT_DB_URL）
python -m alembic upgrade head
```

本地启动服务前需导出与 `.env.example` 一致的环境变量（Compose 会自动注入）：

```bash
uvicorn app.main:app --host 0.0.0.0 --port 8000 --no-access-log
```

## 配置

`app/core/config.py` 中 `ShopOpsSettings` 从环境变量读取配置并做启动校验：

- 必填：`SHOPOPS_ENV`、`SHOPOPS_AGENT_DB_URL`（仅 `mysql+pymysql://`）、`SHOPOPS_AGENT_DB_URL`
  同库的 Python 账号、`JWT_ISSUER`、`JWT_AUDIENCE`、`SERVICE_TOKEN`、`AGENT_TOKEN_ENCRYPTION_KEY`、
  `REDIS_URL`、`RABBITMQ_URL`、`QDRANT_URL`，以及 `JWT_PUBLIC_KEY_PATH` 与 `JWT_JWKS_URL` 二选一。
- 可选/默认：`MODEL_PROVIDER=fake`、`LOG_LEVEL=INFO`、`CORS_ALLOW_ORIGINS`、
  `MODEL_TIMEOUT_SECONDS=60`、`MODEL_MAX_RETRIES=2`、`EMBEDDING_BACKEND/MODEL`、`RERANKER_MODEL`。
- T20/T21 新增配置：`JAVA_INTERNAL_BASE_URL`（默认 `http://127.0.0.1:8080`）、`JAVA_INTERNAL_TIMEOUT_SECONDS=10`、
  `TOOLS_REGISTRY_DIR`（默认仓库相对 `specs/tools`；容器部署需挂载/配置该目录）、
  `AGENT_MAX_STEPS=25`、`AGENT_MAX_TOOL_CALLS=40`、`AGENT_MAX_TOKENS=200000`、`AGENT_MAX_COST_MICROCENTS=5000000`、
  `AGENT_LOOP_DETECTION_THRESHOLD=3`、`AGENT_ACTIVE_TIMEOUT_SECONDS=1800`、`AGENT_MAX_RUN_HOURS=48`、
  `AGENT_MAX_HITL_REQUESTS=5`、`DELEGATION_TTL_HOURS=48`、`APPROVAL_EXPIRY_HOURS=24`、`RAG_TOP_K=8`、
  `AGENT_WORKER_ENABLED/AGENT_SCHEDULER_ENABLED/AGENT_CONSUMER_ENABLED=true` 与轮询/重连间隔。
- T23 RAG 配置：`RAG_CHUNK_TOKENS=600`、`RAG_CHUNK_OVERLAP=80`、`RAG_TOP_K=8`、`RAG_RERANK_TOP_N=5`、`RAG_RRF_K=60`、
  `RAG_MIN_RERANK_SCORE=0.0`、`RAG_QUERY_REWRITE_ENABLED=true`、`RAG_COLLECTION_NAME`（可选覆盖；默认 `knowledge_<模型>_<维度>`）、
  `RAG_VECTOR_BACKEND=qdrant|memory`（未设置时 fake embedding 用 memory 离线确定性，local 用 qdrant）、
  `EMBEDDING_BACKEND=fake|local`（默认 fake）、`EMBEDDING_MODEL=BAAI/bge-small-zh-v1.5`、
  `RERANKER_BACKEND=fake|local`（默认 fake）、`RERANKER_MODEL=BAAI/bge-reranker-v2-m3`、`HUGGINGFACE_CACHE_DIR`。
- T24 配置：`INTENT_HIGH_THRESHOLD=0.8`、`INTENT_MEDIUM_THRESHOLD=0.5`、`INTENT_AMBIGUITY_MARGIN=0.15`、
  `INTENT_LLM_ENABLED=true`（校验 medium ≤ high；高置信 ROUTE、中置信 CLARIFY、低置信 HANDOFF，规则+向量融合低于高阈值或模糊时才调用 LLM）。
- `test` 环境默认不启动后台 Worker/Scheduler/RabbitMQ 消费者，测试可手动驱动；其它环境启动并在 RabbitMQ/DB 暂不可用时降级重连。
- 密钥字段使用 `SecretStr`，配置错误仅报告字段名与错误类型，不回显配置值。
- `prod` 环境拒绝占位密钥、拒绝开启 `SHOPOPS_DEMO_RESET_ENABLED`，并要求 JWT 公钥文件存在。
- `dev/test/demo` 下 JWT 公钥延迟到首次鉴权加载，缺失不阻塞健康检查；本地联调前生成测试密钥：

```bash
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out deploy/secrets/jwt-private.pem
openssl rsa -in deploy/secrets/jwt-private.pem -pubout -out deploy/secrets/jwt-public.pem
```

真实密钥不提交；单元测试使用临时生成的 RSA 密钥。

## 健康检查与响应

- `GET /health`：容器健康检查，返回原始运维 JSON
  `{"status":"ok","service":"agent-python","version":"...","env":"..."}`。
- `GET /api/agent/health`：Nginx 网关路由检查，返回同样的原始运维 JSON，不要求 JWT。
- **健康接口是运维例外，不使用业务 envelope**；业务 `/api/agent/**` 响应统一为
  `{code,message,data,trace_id,request_id}`，错误为 `{code,message,details,trace_id,request_id}`。
- 所有请求透传/生成 UUIDv7 的 `X-Trace-Id`、`X-Request-Id` 并在响应头返回；未捕获异常返回
  `500 INTERNAL_ERROR`，不暴露堆栈或内部异常消息。
- 405 使用 `VALIDATION_ERROR` + HTTP 405；JWKS/密钥依赖不可用使用 `INTERNAL_ERROR` + HTTP 500。

## 结构化日志

- `app/observability/logging.py` 输出单行 JSON，字段遵循实施文档 §11.1：
  `ts/level/service/trace_id/request_id/run_id/user_id/store_id/event/agent_name/tool_name/approval_id/status/error_type/duration_ms/checkpoint_id/message`。
- `service` 固定为 `python`。
- 密码、Token、Authorization、Cookie、私钥、手机号/邮箱/地址等按键名和值模式脱敏；
  不记录请求正文、完整 Prompt、完整 JWT。
- uvicorn 默认 access log 关闭，由 `RequestContextMiddleware` 输出 `event="http.request"` 访问日志。

## Alembic（shopops_agent）

- `migrations/versions/0001_initial_agent_schema.py` 由 `specs/db/shopops_agent.draft.sql` 转写，
  只创建 15 张 Agent/知识/评测表，不创建 `shopops` 业务表。
- `migrations/env.py` 仅读取 `SHOPOPS_AGENT_DB_URL`，不依赖全部应用配置。
- 空库 `upgrade head` 后表集合为：15 张业务表 + `alembic_version`。
- 迁移测试默认用 Testcontainers 启动 `mysql:8.0`（要求 Docker 可用）；也可设置
  `SHOPOPS_TEST_MYSQL_URL` 指向一个**空的可丢弃 MySQL 测试库**，该库会被升级后降级清空。

## Model Gateway

- `MODEL_PROVIDER=fake`（默认）返回 `FakeModelProvider`：无网络、确定性，支持普通文本、
  结构化 JSON（Gateway 做 JSON Schema 校验与有限次格式修复）、工具调用请求，以及
  `timeout`（`MODEL_TIMEOUT`）、`provider_error`（`MODEL_FAILED`）、`format_error`（`MODEL_FORMAT`）失败模式。
- `MODEL_PROVIDER=openai_compatible` 返回 `OpenAICompatibleProvider`：httpx 调用 `/chat/completions`，
  支持工具定义、`response_format` JSON 输出、`MODEL_MAX_RETRIES` 重试、主备模型故障转移
  （`MODEL_NAME` → `FALLBACK_MODEL_NAME`）、usage/cost 解析；不打印 API Key，测试使用 MockTransport，不访问真实外网。
- 成本核算（`app/model_gateway/pricing.py`）：`cost_microcents = tokens × 元/百万 tokens 数值`，按实际响应模型名大小写/空白不敏感匹配；
  上游 `usage.cost_microcents`（或顶层 `cost_microcents`）存在时优先，否则默认定价 `qwen3.8-flash`（输入 0.8 / 缓存命中 0.1 / 输出 2.7）与
  `deepseek-v4.1-flash-1214`（输入 1 / 缓存命中 0.02 / 输出 4），未知模型为 0；支持 `prompt_tokens_details.cached_tokens` /
  `cached_tokens` / `prompt_cache_hit_tokens` 拆分缓存输入，总成本 Decimal 四舍五入（half-up）。可通过 `MODEL_PRICING_JSON`
  覆盖，格式如 `{"qwen3.8-flash":{"input":0.8,"cached_input":0.1,"output":2.7}}`（或 `{"models":{...}}`）。
- 每次调用记录 `ModelCallMetadata` 并写 `agent_model_calls`（Worker 持久化），日志仅记录元数据不记录完整 Prompt。
- Fake 结果不能作为真实能力指标。

## T20/T21 Runtime API 与后台组件

- 业务 API：`POST /api/agent/chat`、`POST/GET /api/agent/runs`、`GET /api/agent/runs/{runId}`、
  `GET /api/agent/runs/{runId}/events`（SSE + `Last-Event-ID` 回放）、`POST .../cancel`、`POST .../resume`、
  `GET .../trace`、`GET .../checkpoints`；均复用用户 RS256 JWT，写接口要求 `Idempotency-Key`。
- Run 创建：Java `/api/internal/authz/check` 校验成员 → Java `/api/internal/auth/delegation` 签发委托令牌 →
  Fernet 加密存 `agent_run_credentials` → 初始事件/Checkpoint；委托令牌只服务端内存解密传递，不写日志/模型/响应。
- Worker：MySQL 8 `FOR UPDATE SKIP LOCKED` DB-lease 领取 PENDING/租约过期 RUNNING/RESUMING；Fake/OpenAI 模型 →
  Context（角色裁剪工具子集）→ Tool Gateway（JSON Schema/系统字段校验、canonical hash、`run_id:call_id` 幂等、
  Native 或 Java 内部工具、HITL 等待）→ 事件/Checkpoint/模型/工具 Trace → 终态；预算/循环/超时阈值全部来自配置。
- RabbitMQ：持久化 topic exchange `shopops.events` + durable queue `shopops.agent.events`（`#` 绑定），
  处理 `ShopOpsEventEnvelope`，按 `approval.*`/业务事件与等待关联键幂等唤醒；RabbitMQ 不可用仅记录日志并退避重连。
- Scheduler：租约过期、活跃超时、最大生命周期、委托过期、等待/事件超时兜底；恢复前校验成员身份/凭据/最新 Checkpoint。
- `AGENT_NATIVE` 为 `generate_listing`（确定性模板、不落库）与 `search_policy/search_sop`（T23 起真实调用
  KnowledgeService RAG，按工具 doc_type/店铺范围过滤，返回带 document_id/version/chunk_id/source/score 的引用；
  无证据返回 `items=[]`/`no_answer=true`，不编造）。Memory 服务提供按店铺隔离、版本递增与软删除。
- 说明：Python 按冻结 OpenAPI 契约调用 Java `/api/internal/authz/check`、`/api/internal/auth/delegation`、
  `/api/internal/tools/invoke`，测试使用 MockTransport/Fake；Java 侧对等实现由并行任务按同一契约联调。

## JWT/JWKS 与内部服务凭证

- 仅接受 RS256 用户 JWT，校验签名、`exp`、`iss`、`aud`，要求 `sub/jti/exp/iss/aud`；
  失败统一 `401 UNAUTHORIZED`。
- `JWT_JWKS_URL` 非空时从 Java JWKS 拉取并缓存公钥，兼容 Java `SuccessEnvelope.data.keys`
  与标准 `{"keys":[]}`；为空时使用 `JWT_PUBLIC_KEY_PATH` 的 PEM 公钥。
- `app/api/deps.py` 提供 `get_current_user`、`require_service_token` 与 DB 会话依赖。
- 内部服务凭证使用常量时间比较，不写日志。

## T23 知识库与 RAG

- 知识 API（均用户 JWT + Java authz 实时角色校验）：`GET/POST /api/agent/knowledge/documents`、
  `GET/PUT /api/agent/knowledge/documents/{id}`、`POST .../{id}/publish`、`POST .../{id}/archive`、
  `POST .../{id}/reindex`、`GET .../{id}/chunks`、`POST /api/agent/knowledge/search`。
  写接口要求 `Idempotency-Key`（服务进程内幂等缓存，同 key 同 body 重放，异 body 409）；平台管理员管理 GLOBAL，
  店铺 `STORE_ADMIN/OPS` 管理，`CS/APPROVER` 只读；发布/归档/重建写 `knowledge_ingest_jobs` 与结构化审计日志 `knowledge.audit`（不进 Action Registry）。
- 摄取：发布 DRAFT → `INGEST` job → 段落/标题/句子递归分块（目标 `rag_chunk_tokens`、重叠 `rag_chunk_overlap`）→
  写 `knowledge_chunks`（PENDING）→ embedding → Qdrant/内存向量库（payload 含 document_id/store_id/scope_key/version/status/doc_type/chunk_no 等）→
  chunks 置 `INDEXED`、job 置 `SUCCEEDED`；失败 mark `FAILED` 保留错误，可通过 reindex 重试；chunk id 由
  `document_id+version+checksum+chunk_no` 确定性派生，reindex 幂等无重复；新版本发布自动归档同范围/类型/标题旧 PUBLISHED 版本，
  archive 后删除向量且不可检索。
- 检索：先按 `PUBLISHED + 生效时间 + scope_key∈{GLOBAL, 当前店铺} + doc_type + chunks.vector_status=INDEXED` 从 DB 取候选；
  BM25（jieba + BM25L，按快照签名缓存）与 dense（embedding + 向量库，受同一 DB 候选集约束）并行召回 → 去重 →
  RRF(k) → Rerank top_n → 返回引用字段；空候选/低于 `rag_min_rerank_score` 返回空 items。
  collection 默认 `knowledge_<embedding_model_slug>_<dimension>`（与未来意图样例集合前缀区分），可用 `RAG_COLLECTION_NAME` 覆盖。
- 离线测试/CI 默认 `EMBEDDING_BACKEND=fake` + `RERANKER_BACKEND=fake`（确定性向量/词法打分，自动内存向量库，不依赖 Qdrant）；
  Qdrant 适配保留 `qdrant-client`，集成测试用 fake/内存向量库。
- Seed 导入：`python scripts/seed_knowledge.py [--seed-file /path/policy-sop-seed.json]`，或
  `KNOWLEDGE_SEED_FILE=/path/policy-sop-seed.json python scripts/seed_knowledge.py`；默认查找仓库
  `backend-java/src/main/resources/seed/knowledge/policy-sop-seed.json`。幂等导入 50 篇 GLOBAL 文档并 publish/分块/索引，
  二次执行全部 skipped，不重复插入文档/chunks/jobs/points。
- 真实模型验证（宿主机/容器）：
  - 安装可选依赖：`pip install -e ".[models]"`（sentence-transformers）。
  - 环境变量：`EMBEDDING_BACKEND=local`、`RERANKER_BACKEND=local`、`EMBEDDING_MODEL=BAAI/bge-small-zh-v1.5`、
    `RERANKER_MODEL=BAAI/bge-reranker-v2-m3`（`EMBEDDING_BACKEND=local` 时默认 `RAG_VECTOR_BACKEND=qdrant`）。
  - 宿主机缓存 `D:/AppData/huggingface_data/huggingface`（含 `hub/models--BAAI--bge-small-zh-v1.5` 与
    `hub/models--BAAI--bge-reranker-v2-m3`）；容器建议挂载该目录到 `/data/huggingface` 并设置
    `HUGGINGFACE_CACHE_DIR=/data/huggingface`（代码自动解析 `hub/` 子目录）或 `HF_HOME=/data/huggingface`，
    离线验证可加 `HF_HUB_OFFLINE=1`、`TRANSFORMERS_OFFLINE=1`。
  - 容器内如需运行 seed 脚本且未打包 Java 种子资源，需额外挂载 seed 文件（如 `/seed/policy-sop-seed.json`）并设 `KNOWLEDGE_SEED_FILE`；
    若使用 Qdrant 需保证容器可访问 `QDRANT_URL`，并挂载 `/data/huggingface`（models 较大）以及已有 `model_cache:/data/models` 可选保留。
    Dockerfile 已包含 `scripts/seed_knowledge.py` 与可选依赖构建参数：容器镜像安装真实模型依赖需
    `docker build --build-arg INSTALL_MODELS=true -t shopops/agent-python:local-models agent-python`（或在 compose build args 设置
    `INSTALL_MODELS: "true"`）；模型环境默认启用 `HF_HUB_OFFLINE=1`/`TRANSFORMERS_OFFLINE=1`，本地加载使用 `local_files_only=True`，
    local CrossEncoder 对低于 0.01 的无关分数按无证据过滤。
  - 真实 smoke 脚本：`scripts/smoke_local_models.py --seed-file /seed/policy-sop-seed.json`（或先执行 `scripts/seed_knowledge.py` 再跑查询；
    输出模型名/维度/加载耗时/每次检索耗时与 document_id/version/chunk_id/rerank_score；无答案查询返回 `returned: 0`）。
  - 可选门控测试：`LIVE_LOCAL_MODELS=1 HUGGINGFACE_CACHE_DIR=... pytest -q tests/test_live_local_models.py`。
  - 真实 Python↔Java live smoke（默认跳过）：`tests/test_live_java_contract.py` 支持原 read-only 契约及 `LIVE_HITL_TOOL` +
    `LIVE_HITL_ARGS_JSON` 的 delegation→read→HITL proposal→best-effort cancel 流程；所需 env：`LIVE_JAVA_BASE_URL`、
    `LIVE_USER_JWT`、`LIVE_STORE_ID`、`LIVE_SERVICE_TOKEN`、`LIVE_RUN_ID`。

## T24 动态 Skill / 意图 / 客服工作流 / MCP

- Skill：`app/skills/` 内置 `customer_service`（14 个工具，按 `specs/tools/*.json` 的 `required_roles` 与角色再收敛；CS 可提案退款但无 list_products，
  APPROVER 仅只读，STORE_ADMIN/OPS 全量）及 `product_ops/inventory_ops/ads_ops/anomaly_ops/marketing_ops/ops_general`；
  `SkillResolver.resolve(roles, domain/intent, agent_name, mcp_scope)` 返回 `injected_skills/allowed_tools/hitl_policy/prompt_refs/limits`。
  ToolGateway `allowed_tools`/`skill_context` 不在白名单直接 `REJECTED/FORBIDDEN` 不调 Java；Worker 按 Roles∩allowed_tools 过滤模型可见工具 Schema，Checkpoint 记录注入结果。
- 意图：`app/intent/` 三路融合——规则关键词/正则（标准问法高分）、向量样例索引（9 类种子样例，独立命名 `intent_<model>_<dim>`，Fake/本地 Embedder 可切换）、
  LLM few-shot（仅融合低于高阈值或模糊时调用，结构化输出 `{intents:[{intent,confidence,entities}],reason}`；超时/解析失败按低置信 DEGRADED/HANDOFF）。
  支持 primary/secondary 多意图、ticket/order/product/sku/refund/tracking/address 实体抽取、阈值配置化；用户文本视为不可信数据，不能更改系统规则。
- 客服工作流：goal 含客服/工单/ticket 等语义时由 `WorkflowRegistry` 路由；普通 goal 保持既有 T21 通用循环。
  流程：加载 `get_support_ticket`（无 ticket 澄清、无权限/不存在转 MANUAL）→ 最新用户消息三路意图 → `customer_service` Skill 注入写 Checkpoint/事件 →
  按意图执行：ORDER_STATUS/LOGISTICS/PRODUCT_INFO/INVENTORY 调对应只读工具；REFUND_RETURN 查订单+`search_policy`，仅通过 `propose_refund` 建 APPROVAL 提案；
  COMPLAINT/URGENT 查 `search_sop`/`search_policy` 引用；MODIFY_ADDRESS 仅引导/草稿说明，不直接改地址；HUMAN 调 `transfer_to_human` 转 MANUAL；
  高置信 `draft_customer_reply`（DRAFT+citations_json）→ `send_customer_reply` 返回 WAITING_HUMAN 进入 `WAITING_CONFIRMATION`；
  中置信仅澄清（无业务写）；低置信/无证据/冲突转人工 MANUAL；确认/审批事件通过 RabbitMQ/EventConsumer 恢复，恢复时用 `get_support_ticket`
  验证消息 SENT 或 `get_order_detail` 验证退款状态，不重复 draft/send/propose，不伪造“已发送/已退款”；上下文按 ticket_id 隔离保存于 Checkpoint。
- 五类业务工作流：`app/workflows/{product,inventory,ads,anomaly,marketing}.py` 由 `WorkflowRegistry` 按 goal 与活动 workflow 路由；
  每个 workflow 注入对应域 Skill（`product_ops/inventory_ops/ads_ops/anomaly_ops/marketing_ops`），所有工具经 ToolGateway 白名单；
  ModelGateway 做可选结构化分析（Fake/异常时回退确定性计划，`needs_human` 转 MANUAL 且不继续写操作），保留 `execution_mode/routing_reason/工具轨迹/Checkpoint`。
  - 商品：列表/详情/合规/listing（native 仅建议不落库）；草稿创建/更新走 CONFIRMATION；发布/改价/下架/回滚仅 APPROVAL 提案，恢复后读 `get_product` 校验状态/价格/版本，不伪造发布成功。
  - 库存：低库存/库存/销量趋势/预测/采购单只读；采购单与库存调整仅 APPROVAL 提案，恢复后用 `list_purchase_orders`/`get_inventory` 对比验证；缺失数据说明不编造，超时/越权转 MANUAL。
  - 广告：表现/低 ROAS/异常解释/导入状态引用实际指标、时间范围与证据；CSV 导入 CONFIRMATION，暂停/预算 APPROVAL，恢复广告 CONFIRMATION；恢复读取批次/活动状态，不重复执行。
  - 异常：扫描/列表/上下文/RAG（SOP/政策仅政策规则问题触发并附引用）/方案/确认动作/审批提案/验证/关闭；低置信或证据冲突（含 `conflicts`）直接 MANUAL；关闭前必须 `verify_anomaly_result` 通过；支持退款/补偿/补发/采购/库存调整提案（anomaly_ops manifest 已补齐）。
  - 营销：秒杀/优惠券候选、表现、风险检查（引用证据，冲突转人工）；创建计划仅 DRAFT 不发布；发布/增加库存/数量 APPROVAL；暂停/恢复/结束 CONFIRMATION；恢复通过表现接口校验状态/数量。
- MCP façade（P1 补强）：`POST /api/agent/mcp` JSON-RPC 2.0，支持 `initialize`、`ping`、`tools/list`、`tools/call`（`Accept: text/event-stream` 返回单条 SSE 事件）；
  需用户 JWT + `X-Store-Id`，实时 Java authz 后按角色/Skill/mcp_scope 过滤工具；`tools/call` 仍经 Java delegation + ToolGateway（原生/Java），HITL 返回 `WAITING_HUMAN`/`approval_id` 不绕过 Java。
  `run_id/call_id` 由 MCP session（`Mcp-Session-Id`/`session_id`）与 JSON-RPC request id + store/user + tool + canonical args hash 确定性派生；
  重试复用已持久化 `agent_tool_calls` 结果（不重复 delegation/提案/副作用）。每次调用持久化 `agent_runs`、加密的 `agent_run_credentials`、脱敏 `agent_tool_calls`；
  HITL 建立真实 `agent_run_waits`（approval 关联持久化 Run），可用现有 Run 取消 API 取消并由 EventConsumer 唤醒最小 `McpResumeWorkflow`（不重复调用工具、仅记录事件结果）。
  缺口：MCP 无服务端会话注册表与同步推送恢复结果；客户端需复用 request/session id 重试获取已解决 Run 摘要，业务级只读验证由调用方/领域工作流负责。MCP 外部工具（Client）二期扩展未实现。

## T25 多 Agent 受控协作

- 混合路由：`app/routing/router.py`；`POST /api/agent/runs` 显式 `execution_mode` 优先（显式 MULTI 在开关关闭时降级 SINGLE 并记录原因），
  `/runs` 未传与 `/api/agent/chat` 按 `AGENT_MULTI_ENABLED` 自动路由；规则识别单域/明确跨域，模糊/复杂候选最多调用一次
  ModelGateway 严格 JSON 分类 `{mode,confidence,domains,reasons}`；仅 `confidence >= AGENT_MULTI_CONFIDENCE_THRESHOLD` 且 domains≥2 才 MULTI，
  低置信/非法 JSON/超时/注入文本保守回退 SINGLE。路由决定写入 `agent_runs.execution_mode`、Checkpoint state 顶层
  `routing_reason/confidence/domains/routing`、`run.created` 事件与 RunDetail `result_summary`（不存 Prompt；保持冻结 OpenAPI 字段）。
- 编排：`app/multi_agent/workflow.py`；MULTI 父 Run `agent_name=supervisor`，按主管计划为实际参与专家创建 `parent_run_id` 子 Run
  （`execution_mode=MULTI`、`agent_name=*_expert`，含事件/Checkpoint/状态/独立模型与工具记录）；普通 Worker 只领取 `parent_run_id IS NULL`
  的 Run，子 Run 不被重复领取；父 Run 汇总并限制步骤/工具/Token/成本预算；取消父 Run 会级联取消未终态子 Run。
- 专家：`app/multi_agent/experts.py` 通过 `SkillResolver` + 角色交集解析本域 Skill，并硬过滤为只读/计算工具（含 `search_policy/search_sop`）；
  输出固定结构化结果 `{conclusion,evidence_ids,suggested_actions,risk_level,confidence,open_issues}`，经 Checkpoint/事件传递，不做自由聊天。
- 审核：`app/multi_agent/reviewer.py` 只读检查证据是否来自真实工具、政策引用、角色权限、HITL 要求、禁止副作用/编造/直接执行声明；
  审核不调用任何工具；不通过时父 Run 转 MANUAL，无任何写副作用。
- 冲突与统一审批：`app/multi_agent/conflict.py` 按 工具业务事实 > 安全/政策 > 库存/履约/资金风险 > 增长建议 记录冲突并抑制被覆盖提案；
  不可解工具事实冲突转 MANUAL。主管仅允许调用只读工具与 APPROVAL/CONFIRMATION 提案工具，统一创建审批并复用既有 Wait/Event 恢复/
  读工具验证/不重复提案契约；其他写工具（direct write）不会进入主管白名单。
- 测试：`tests/test_routing.py`、`tests/test_multi_agent.py` 覆盖显式模式/自动路由/阈值/超时/非法输出/开关/注入、父子 Run/Trace/预算、
  专家越权拒绝、审核拒绝无证据与伪造证据/越权动作、冲突优先级与不可解 MANUAL、统一审批等待恢复验证不重复、取消/超时/预算/子 Run 不可领取。

## T30 评测编排骨架（最小）

- API（仅 PLATFORM_ADMIN，OpenAPI 契约）：`GET/POST /api/agent/eval/cases`、`POST/GET /api/agent/eval/runs`、
  `GET /api/agent/eval/runs/{id}`、`GET .../results`、`GET .../report`、`POST .../cancel`；使用既有
  `eval_cases/eval_runs/eval_results` 三张表，无新增表/DDL。
- 编排：`app/eval/service.py` 异步执行 case × repeat：Java `/api/internal/eval/stores` 建隔离 EVAL 店 →
  `/fixtures` 写入 initial_state 返回 ref_map → 现有 `RunService` 创建 Agent Run（按 case 自动路由，复用 Worker/Checkpoint/Trace）→
  `/verify` 调 Java 确定性 Verifier → 写 `eval_results`（checks/failure_type/tokens/cost/latency）→ `/cleanup` 归档 EVAL 店 →
  汇总 `report`（分母、任务指标、安全门禁、失败分类、效率）并支持取消/保留已完成结果。
- Java 客户端 `app/tools/java_client.py` 新增 `create_eval_store/apply_eval_fixture/verify_eval/cleanup_eval`（X-Service-Token）；
  测试用 `tests/test_eval_skeleton.py` 的 FakeJavaClient stub 验证完整链路。
- 缺口：未造 150 条正式数据集；`initial_state.fixtures.policies` 的 Agent KB 写入、approval_script 自动审批脚本、多 Agent 单独报告
  与完整 RAG/工具/审批指标聚合仍待 T30 后续；运行中 Java 容器需包含最新 `/api/internal/eval/**` 路由，且 EVAL 店 Agent 运行
  需要可用的非平台管理员评测成员凭据（当前骨架复用调用者 JWT，平台管理员在真实 Java EVAL 店会被 StoreAuthzService 拒绝）。

## 真实全闭环 smoke（商品 / 广告 / 库存 / 客服）

- 脚本：`scripts/live_closed_loop_smoke.py`（宿主 venv 运行，依赖本地 Java/Agent 容器与真实模型/RAG，不使用 Fake/Mock）。
  默认跑四条链路：商品草稿 CONFIRMATION→发布 APPROVAL→ONLINE；广告表现/低ROAS/异常证据→暂停/预算 APPROVAL→恢复 CONFIRMATION；
  库存低库存/趋势/预测→采购单/库存调整 APPROVAL→回读验证；客服真实 LLM 意图→RAG citation→草稿→发送 CONFIRMATION→SENT，
  并校验 Java 查单/物流/商品/库存工具、无答案检索与越权拒绝。
- 脚本自动注册唯一临时管理员/APPROVER/买家/店铺，从 `.env`/环境变量读取模型配置但绝不打印 API Key；结束时删除临时业务/Agent
  数据（含 outbox/audit/processed_events 关联）并校验清理结果；只读快照 DEMO 店铺数据并在报告中确认未变。支持 `--only product|ads|inventory|customer`，
  `--keep` 仅用于调试。运行示例：`.venv/Scripts/python.exe scripts/live_closed_loop_smoke.py`。

## Qdrant 封装

`app/rag/qdrant.py` 提供健康检查、collection 创建与 T23 向量追加/检索/按 document 删除适配；
单元测试通过 fake 异步客户端/内存向量库覆盖，不依赖运行中的 Qdrant。

## Docker 与 Compose

```bash
# 仓库根目录
docker compose --profile core config
docker compose --profile core up -d --build
scripts/healthcheck core
```

容器入口 `scripts/entrypoint.sh` 先执行 `python -m alembic upgrade head`，成功后才启动 uvicorn；
迁移失败直接退出，不吞错。镜像以非 root 用户运行，保留 `/health` Docker healthcheck。
Dockerfile 支持构建参数 `PIP_INDEX_URL`（默认 `https://pypi.tuna.tsinghua.edu.cn/simple`），
在其它网络环境可通过 `docker build --build-arg PIP_INDEX_URL=https://pypi.org/simple ...` 覆盖；
可选 `INSTALL_MODELS=true` 安装 `.[models]`（sentence-transformers + torch），默认 false 保持核心镜像与 CI 轻量。

## 当前不在范围

- T30 150 条数据集/完整评测指标与 Judge/审批脚本；前端知识/评测页面；MCP 外部工具（Client）二期与服务端会话推送。
- `/metrics` 指标接口留给后续观测任务。
- 不修改冻结契约 `specs/**`；Python 不访问 `shopops` 业务库；写工具只经 Java Action Registry/白名单。
