# ShopOps Agent Harness（agent-python）

T20/T21/T22 已实现：62 工具 Registry/Gateway、Java 内部委托/工具客户端、Run/Checkpoint/Wait/Cancel/Resume/SSE/Trace API、
DB-lease Worker、Scheduler、RabbitMQ 消费、Context/Policy/Memory 基线与 OpenAI-compatible Model Gateway。
RAG 检索（T23）、六类业务工作流（T24）与多 Agent/评测（T25/T30+）仍待后续任务。

## 目录结构

```text
app/
  api/                 HTTP 路由、异常处理、鉴权依赖
  core/                配置、错误码、UUIDv7、JWT/JWKS、内部服务凭证
  observability/       JSON 日志、脱敏、上下文、middleware
  schemas/             统一 success/error envelope
  db/                  引擎/会话、DeclarativeBase
  model_gateway/       Provider 契约、Fake / OpenAI-compatible Provider、格式修复 Gateway
  rag/                 Qdrant 客户端封装骨架（T23 接入检索）
  tools/               62 工具 Registry、Tool Gateway、Java 内部客户端、AGENT_NATIVE 处理器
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
- `AGENT_NATIVE` 仅 `generate_listing`（确定性模板、不落库）与 `search_policy/search_sop`（RAG 接口抽象；
  T23 前显式返回空 items/pending，不编造政策内容）。Memory 服务提供按店铺隔离、版本递增与软删除。
- 说明：Python 按冻结 OpenAPI 契约调用 Java `/api/internal/authz/check`、`/api/internal/auth/delegation`、
  `/api/internal/tools/invoke`，测试使用 MockTransport/Fake；Java 侧对等实现由并行任务按同一契约联调。

## JWT/JWKS 与内部服务凭证

- 仅接受 RS256 用户 JWT，校验签名、`exp`、`iss`、`aud`，要求 `sub/jti/exp/iss/aud`；
  失败统一 `401 UNAUTHORIZED`。
- `JWT_JWKS_URL` 非空时从 Java JWKS 拉取并缓存公钥，兼容 Java `SuccessEnvelope.data.keys`
  与标准 `{"keys":[]}`；为空时使用 `JWT_PUBLIC_KEY_PATH` 的 PEM 公钥。
- `app/api/deps.py` 提供 `get_current_user`、`require_service_token` 与 DB 会话依赖。
- 内部服务凭证使用常量时间比较，不写日志。

## Qdrant 封装

`app/rag/qdrant.py` 提供健康检查、collection 存在性与幂等创建方法；T03 不写业务向量，
测试通过 fake 异步客户端覆盖，不依赖运行中的 Qdrant。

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
在其它网络环境可通过 `docker build --build-arg PIP_INDEX_URL=https://pypi.org/simple ...` 覆盖。

## 当前不在范围

- T23 真实 RAG 摄取/混合检索/重排与知识管理 API；T24 六类业务工作流与 Java Handler 实现；T25 多 Agent 路由；T30+ 评测。
- `/metrics` 指标接口留给后续观测任务。
- 不修改冻结契约 `specs/**`；Python 不访问 `shopops` 业务库；写工具只经 Java Action Registry/白名单。
