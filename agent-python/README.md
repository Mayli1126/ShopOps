# ShopOps Agent Harness（agent-python）

T03 阶段 0 骨架：Python 3.12 + FastAPI + SQLAlchemy/Alembic + JWT/JWKS + Fake Model Provider + Qdrant 封装。
业务 Runtime、工具调用、RAG、评测与真实模型网关分别由 T20–T25 / T30–T32 填充；本目录当前不实现业务 API。

## 目录结构

```text
app/
  api/                 HTTP 路由、异常处理、鉴权依赖
  core/                配置、错误码、UUIDv7、JWT/JWKS、内部服务凭证
  observability/       JSON 日志、脱敏、上下文、middleware
  schemas/             统一 success/error envelope
  db/                  引擎/会话、DeclarativeBase
  model_gateway/       Provider 契约、FakeModelProvider、Gateway 骨架
  rag/                 Qdrant 客户端封装骨架
  models/ runtime/ context/ memory/ tools/ policy/ eval/   后续任务模块骨架
migrations/            Alembic V1（shopops_agent 15 张表）
tests/                 单元测试 + Testcontainers MySQL 迁移测试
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

## Fake Model Provider

- `MODEL_PROVIDER=fake`（默认）返回 `FakeModelProvider`：无网络、确定性，支持普通文本、
  结构化 JSON（Gateway 用 `response_schema` 做 JSON Schema 校验）、工具调用请求，
  以及 `timeout`（`MODEL_TIMEOUT`）、`provider_error`（`MODEL_FAILED`）、
  `format_error`（`MODEL_FORMAT`）失败模式。
- 每次调用记录 `ModelCallMetadata`（provider/model/purpose/step/prompt_version/request_id/
  tokens/cost/latency/status/error_code）并写结构化日志 `event="model.call"`；不持久化数据库，
  T22 接入真实网关与 `agent_model_calls`。
- `MODEL_PROVIDER=openai_compatible` 在 T03 显式报未实现错误，不静默回退 Fake、不发起真实请求。
- Fake 结果不能作为真实能力指标。

## JWT/JWKS 与内部服务凭证

- 仅接受 RS256 用户 JWT，校验签名、`exp`、`iss`、`aud`，要求 `sub/jti/exp/iss/aud`；
  失败统一 `401 UNAUTHORIZED`。
- `JWT_JWKS_URL` 非空时从 Java JWKS 拉取并缓存公钥，兼容 Java `SuccessEnvelope.data.keys`
  与标准 `{"keys":[]}`；为空时使用 `JWT_PUBLIC_KEY_PATH` 的 PEM 公钥。
- `app/api/deps.py` 提供 `get_current_user` 与 `require_service_token` 依赖骨架，当前不挂载任何业务路由。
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

## 明确不在 T03 范围

- 业务 Agent API、Runtime/Checkpoint/工具网关、RAG 摄取与检索、评测逻辑、真实模型调用。
- `/metrics` 指标接口：按主管裁决留给 T26/T27，T03 不新增 `prometheus-client` 依赖。
- 不修改冻结契约 `specs/**`；不实现审批/业务动作；不宣称任何业务验收编号完成。
