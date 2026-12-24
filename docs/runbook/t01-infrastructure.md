# T01 基础设施运行说明（ShopOps v2.1 阶段 0）

> 范围：Monorepo 目录、Compose core/observability profile、Nginx 路由与隔离、MySQL 双库双账号初始化、`.env.example`、健康检查脚本与 CI 骨架。  
> T01 仅提供最小健康占位服务；T02/T03/T04 会分别替换 Java/Python/前端骨架。T01 不宣称任何业务验收项完成。

## 0. 顶层目录边界（唯一规范）

| 顶层目录 | 边界 |
|---|---|
| `backend-java/` | Java 21 Spring Boot 模块化单体（T02 替换 T01 占位）；Java 评测 fixture/Verifier 位于其中独立 `evalfixture` 模块 |
| `agent-python/` | Python Agent Harness（FastAPI、runtime/context/memory/tools/policy/model_gateway/rag/trace 等；T03 替换占位） |
| `frontend/` | React + TypeScript 前端（T04 替换占位） |
| `evaluation/` | 评测资产目录（150 条数据集、Rubric、评测配置、运行脚本/报告；T30–T32 使用；不放业务代码） |
| `tests/` | 跨服务测试（contract/e2e/concurrency/fault/load）；各模块单元/集成测试仍在各自模块内 |
| `deploy/` | Compose 配置源（Nginx、MySQL init、Prometheus/Grafana、密钥占位说明）；根入口为 `docker-compose.yml` |
| `specs/` | T00 已冻结契约（不得修改） |
| `scripts/` | 仓库级脚本（`check-contracts`、`dev-up`、`healthcheck`、`dev-down`、`check-nginx-isolation`） |
| `docs/` | `docs/adr/`（已冻结）+ `docs/runbook/` 等公开文档；内部 PRD 不进入 git |
| `.github/` | T01 CI 骨架（`.github/workflows/ci.yml`） |

根目录 `docker-compose.yml` 为标准 Compose 入口，**从仓库根目录执行**：

```bash
docker compose --profile core up -d --build
```

或使用封装脚本 `scripts/dev-up`（等价于上述命令 + `scripts/healthcheck core`）。

## 1. 前置条件

- Docker 29 / Docker Compose v5
- Python 3.12（用于 `scripts/check-contracts` 与 `scripts/check-nginx-isolation`）
- 不需要本机安装 MySQL/Redis/RabbitMQ/Qdrant，全部由 Compose 提供

## 2. 配置环境变量

```bash
cp .env.example .env
# 编辑 .env，将所有 change-me / replace-me 占位符替换为本地值
```

说明：

- `.env` 被 `.gitignore` 忽略，不提交。
- JWT 私钥/公钥默认路径为 `deploy/secrets/jwt-private.pem` 与 `deploy/secrets/jwt-public.pem`；该目录除 README/.gitignore 外全部忽略。本地可生成一次性测试密钥（T01 占位服务暂不读取）：

```bash
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out deploy/secrets/jwt-private.pem
openssl rsa -in deploy/secrets/jwt-private.pem -pubout -out deploy/secrets/jwt-public.pem
```

- 如果没有创建 `.env`，Compose 会使用内置的非真实占位默认值，仅用于本地配置/连通性检查；真实环境必须使用 `.env`。

## 3. 一键启动（core profile）

```bash
scripts/dev-up
```

等价命令：

```bash
docker compose --profile core up -d --build
scripts/healthcheck core
```

启动顺序与依赖：

1. `mysql`（健康后）→ `backend-java`、`agent-python`
2. `redis` / `rabbitmq` / `qdrant` 健康后 → `backend-java` / `agent-python`
3. `frontend`、`backend-java`、`agent-python` 健康后 → `nginx`

健康检查命令：

```bash
scripts/healthcheck core
```

脚本会等待 8 个服务健康，并校验网关端点：

- `/nginx-health` → 200 `ok`
- `/` → 200 `ShopOps` 占位页
- `/api/ops/health` → 200 `{"status":"UP",...}`（路由到 backend-java）
- `/api/agent/health` → 200 `{"status":"ok",...}`（路由到 agent-python）

失败时脚本返回非 0 并打印 `docker compose ps` 与各服务最近日志，**不吞掉启动/迁移错误**。

## 4. 服务与端口（默认值，均可通过 `.env` 覆盖）

| 服务 | 容器端口 | 主机映射 | 说明 |
|---|---|---|---|
| nginx | 80 | `${NGINX_HTTP_PORT:-80}` | 统一入口/反向代理/SSE |
| frontend | 80 | 不发布 | T01 静态占位页；T04 替换 |
| backend-java | 8080 | `127.0.0.1:${BACKEND_JAVA_PORT:-8080}` | `/actuator/health`、`/api/ops/health` 占位；T02 替换 |
| agent-python | 8000 | `127.0.0.1:${AGENT_PYTHON_PORT:-8000}` | `/health`、`/api/agent/health` 占位；T03 替换 |
| mysql | 3306 | `127.0.0.1:${MYSQL_PORT:-3306}` | MySQL 8，初始化 `shopops`/`shopops_agent` 双库双账号 |
| redis | 6379 | `127.0.0.1:${REDIS_PORT:-6379}` | Redis 7，AOF 持久化 |
| rabbitmq | 5672/15672 | `127.0.0.1:${RABBITMQ_PORT:-5672}` / `127.0.0.1:${RABBITMQ_MANAGEMENT_PORT:-15672}` | RabbitMQ 3 management |
| qdrant | 6333/6334 | `127.0.0.1:${QDRANT_HTTP_PORT:-6333}` / `127.0.0.1:${QDRANT_GRPC_PORT:-6334}` | 向量库 |
| prometheus | 9090 | `127.0.0.1:${PROMETHEUS_PORT:-9090}` | observability profile |
| grafana | 3000 | `127.0.0.1:${GRAFANA_PORT:-3000}` | observability profile；仅 `PLATFORM_ADMIN`（§14.2） |

## 5. Nginx 路由与隔离（§15.1 / §14.2）

配置文件：`deploy/nginx/conf.d/default.conf`

- `/` → `frontend:80`
- `/api/agent/**` → `agent-python:8000`（SSE 关闭缓冲、超时 3600s、透传 `Last-Event-ID`）
- `/api/callbacks/**` → `backend-java:8080`（验签由应用完成）
- `/api/**`（除 `/api/internal/**`）→ `backend-java:8080`
- `/api/internal/**` → 仅 `allow 127.0.0.1; allow 172.30.0.0/24; deny all;`，代理到 `backend-java:8080`
- `/grafana/`、`/prometheus/` → 仅 loopback + 服务网段允许，公开访问返回 403/拒绝；Grafana 通过子路径 `GF_SERVER_SERVE_FROM_SUB_PATH=true` 运行

静态检查：

```bash
python scripts/check-nginx-isolation
```

## 6. MySQL 双库双账号（§2.2）

初始化脚本：`deploy/mysql/init/01-create-databases.sh`（仅在数据卷首次初始化时执行）。

| 逻辑库 | 账号 | 权限 |
|---|---|---|
| `shopops` | `${SHOPOPS_JAVA_DB_USER}`（默认 `shopops_java`） | 仅 `shopops.*` |
| `shopops_agent` | `${SHOPOPS_PYTHON_DB_USER}`（默认 `shopops_python`） | 仅 `shopops_agent.*` |

- 账号密码来自 `.env` / Compose 环境变量，脚本不保存固定密码。
- Java 账号不能访问 `shopops_agent`，Python 账号不能访问 `shopops`。
- 如需重新执行初始化，先停止并删除 MySQL 数据卷（会清空本地数据）：

```bash
scripts/dev-down
docker compose --profile core down -v   # 仅本地开发：删除 mysql_data 等全部命名卷
```

## 7. observability profile

```bash
docker compose --profile observability up -d --build
scripts/healthcheck observability
```

- `prometheus` 配置：`deploy/prometheus/prometheus.yml`（包含 `prometheus`、`backend-java`、`agent-python` 抓取任务占位）
- `grafana` 配置：`deploy/grafana/provisioning/**` 与 `deploy/grafana/dashboards/shopops-overview.json`
- Prometheus/Grafana 仅绑定 `127.0.0.1`，Nginx 侧也仅允许 loopback + 服务网段；不对运营端公网暴露（§14.2）。
- 真实指标埋点归 T26/T27；当前为 T01 配置占位。

## 8. 停止服务

```bash
scripts/dev-down                 # 停止并删除容器/网络，保留数据卷
scripts/dev-down --volumes       # 同时删除数据卷（清空本地数据，慎用）
```

或：

```bash
docker compose --profile core down
docker compose --profile observability down
```

## 9. 数据卷与路径（§15.1）

| 命名卷 | 容器内路径 | 用途 |
|---|---|---|
| `mysql_data` | `/var/lib/mysql` | MySQL 数据 |
| `redis_data` | `/data` | Redis AOF/RDB |
| `rabbitmq_data` | `/var/lib/rabbitmq` | RabbitMQ 数据 |
| `qdrant_data` | `/qdrant/storage` | Qdrant 向量数据 |
| `uploads_data` | `/data/uploads`（挂载到 backend-java） | 广告 CSV 上传文件等 |
| `model_cache` | `/data/models`（挂载到 agent-python） | Embedding/Reranker 模型缓存 |
| `prometheus_data` | `/prometheus` | Prometheus TSDB |
| `grafana_data` | `/var/lib/grafana` | Grafana 数据 |

查看卷位置：`docker volume inspect shopops_mysql_data` 等。重建方法：`scripts/dev-down --volumes` 后重新 `scripts/dev-up`；迁移在 T02/T03 接入后由 Flyway/Alembic 自动执行。

## 10. 验证命令（T01 交付）

```bash
python -c "import json,pathlib; [json.loads(p.read_text(encoding='utf-8')) for p in pathlib.Path('specs').rglob('*.json')]"
python scripts/check-contracts
python scripts/check-nginx-isolation
docker compose --profile core config >/dev/null
docker compose --profile observability config >/dev/null
docker compose --profile core up -d --build
scripts/healthcheck core
docker compose --profile observability up -d --build
scripts/healthcheck observability
git status --short
```

## 11. 已知边界

- T01 的 Java/Python/前端均为最小健康占位，不含任何业务代码/数据库迁移/Agent 能力；T02/T03/T04 会替换。
- T01 不实现真实模型 API Key、JWT 签发、RAG、审批或评测。
- 阶段 0 的“两库空库迁移成功/T05 种子”需在 T02/T03/T05 完成后满足；本文件不宣称其已完成。
- Docker Desktop 环境下 80 端口如被占用，可在 `.env` 设置 `NGINX_HTTP_PORT=8080` 等覆盖主机映射端口；容器内端口不变。
