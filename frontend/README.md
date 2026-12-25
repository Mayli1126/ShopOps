# ShopOps 前端（T04 骨架）

React 18 + TypeScript + Vite + Ant Design 5 + ECharts 6 + SSE 客户端骨架。页面为可构建、可测试、可联调的骨架：除登录/注册表单外，所有页面明确标识「占位 · 待接后端」，不展示伪造的商品、订单、指标、审批或 Agent 数据。

## 环境与命令

要求 Node 24（`>=24 <25`）、pnpm `12.30.1`（`packageManager` 已固定）。

```bash
cd frontend
pnpm install --frozen-lockfile
pnpm test          # Vitest + Testing Library
pnpm build         # tsc --noEmit && vite build
pnpm dev           # Vite 开发服务器，/api 代理到 VITE_DEV_API_TARGET（默认 http://127.0.0.1:80）
pnpm gen:api       # 从 ../specs 重新生成 OpenAPI 类型与错误码目录
```

- `pnpm-lock.yaml` 由 pnpm 12.30.1 首次生成并提交，保证 `--frozen-lockfile` 可复现。
- `pnpm-workspace.yaml` 仅用于允许 `esbuild` 安装脚本（pnpm 12 的 `allowBuilds` 配置）。
- `pnpm gen:api` 生成并提交以下文件，Docker 构建不依赖 `../specs`：
  - `src/api/generated/java.ts`
  - `src/api/generated/agent.ts`
  - `src/api/generated/errorCatalog.ts`
- 修改 `specs/` 后需执行 `pnpm gen:api` 并提交生成文件；不得手改生成的接口/错误码。

## 路由与页面

全部 §10.1 路由均在 `src/app/routeConfig.ts` 注册，共 51 个路由：

- 公共：`/login`、`/register`
- 商城公共：`/`、`/category/:categoryId`、`/search`、`/products/:id`、`/flash-sales`、`/flash-sales/:activityId`、`/coupons`
- 消费者：`/cart`、`/checkout`、`/addresses`、`/orders`、`/orders/:id`、`/my-coupons`、`/notifications`、`/support`、`/support/:ticketId`
- 运营端：`/ops` 及商品/库存/采购/订单/退款/广告/客服/异常/营销/审批/审计/通知/Agent/Trace/评测/知识/记忆/店铺/成员 全部子路由

`src/app/routes.tsx` 使用集中式 `RouteAccess` 元数据与守卫：

- 未登录访问受保护页面跳转 `/login?next=...`
- 按 D16 店铺负责人模型：`STORE_ADMIN` 可进入全部店铺运营页面（商品/库存/广告/客服/异常/营销/审批/Agent/知识/记忆/成员/配置等）；`/ops/eval` 仍仅 `PLATFORM_ADMIN`
- `OPS`/`CS`/`APPROVER` 保留岗位角色授权；平台管理员不进入店铺审批/业务写操作页面，仅系统级 Trace/评测等入口
- `ApprovalActionButtons`（`src/components/approvals/`）按 D16 控制审批/确认按钮：`STORE_ADMIN` 与 `APPROVER` 可审批 `APPROVAL`，但申请人等于当前用户时隐藏并提示“不能审批自己发起的申请”；平台管理员永不显示业务审批操作；`CONFIRMATION` 支持 `STORE_ADMIN`、申请人本人或 action 明确允许的岗位角色
- 前端隐藏无权入口与按钮，最终权限仍由后端接口校验

## 认证与令牌约定

- **访问令牌只存内存**（`src/auth/tokenMemory.ts`），不写入 `localStorage`/`sessionStorage`、不做持久化状态、不打印。
- **刷新令牌**通过 `RefreshTokenStorage` 抽象管理：
  - 默认 `MemoryRefreshTokenStorage`：T04 页面刷新后需重新登录；
  - 预留 `CookieRefreshTokenStorage`（`VITE_AUTH_REFRESH_MODE=cookie`），等待 T06 后端接入 HttpOnly/Secure/SameSite Cookie 后启用持久刷新。
  - 不使用 `localStorage`/`sessionStorage` 保存刷新令牌。
- 登录流程：`POST /api/auth/login` → 保存内存 access / refresh storage → `GET /api/auth/me`；注册仅调用 `POST /api/auth/register`，不自动登录。
- 401 时单飞调用 `POST /api/auth/refresh`（并发请求共享一次），成功后重试原请求一次并复用同一 `Idempotency-Key` 与 `X-Trace-Id`；失败清理会话并回到登录页。
- 只能持久化非敏感的 `shopops:selectedStoreId`；店铺切换会校验成员资格、递增 `storeEpoch`、重挂载店铺作用域页面，后续请求携带新的 `X-Store-Id`。

**T06 前限制**：认证/店铺后端尚未实现，登录/注册页只完成真实表单与错误态验证，联调会显示真实接口错误，不伪造登录成功。

## 请求层

`src/api/client.ts`：

- 解析统一成功/错误 envelope `{code,message,data,details,trace_id,request_id}`。
- 错误码文案来自 `specs/errors/error-codes.json` 生成的 `errorCatalog.ts`；未知错误回退后端 message，不展示堆栈。
- 自动注入 `Authorization`、`X-Store-Id`（`/api/ops/**`、`/api/agent/**`）、UUIDv7 `X-Trace-Id`。
- 写接口自动生成 UUIDv7 `Idempotency-Key`；配合 `useIdempotentAction` 实现防重复点击、失败重试复用同一 key、成功后新操作新 key。
- 超时/网络异常映射为客户端错误源，与后端稳定错误码区分；`Retry-After` 可解析。

## SSE 客户端

`src/sse/` 使用 fetch ReadableStream（非 `EventSource`，以便携带 `Authorization` 与 `Last-Event-ID`）：

- 支持分块解析、多行 data、`event/id/retry`、注释心跳；
- 断线后按 `Last-Event-ID` 重连、指数退避、心跳超时重连；
- 超过最大重试次数触发 `onFallback`，`useRunEvents` 切换为 `GET /api/agent/runs/{runId}` 轮询兜底；
- Run 事件映射覆盖 `run.created/run.status/agent.step/model.delta/tool.call/tool.result/hitl.required/run.completed/run.failed/heartbeat`；页面刷新以服务端 GET 状态为准。

## 通用状态组件

`src/components/states/StateView.tsx` 提供：加载、空、错误、无权限、404、禁用/下架、库存不足、售罄/限购、支付中、审批等待、执行中、执行失败、人工接管，以及重试入口。错误态只显示可读文案/错误码/可选 trace，不展示堆栈或内部细节。

`src/components/charts/EChart.tsx` 提供 ECharts 懒初始化、ResizeObserver 适配与空状态占位；T04 不注入假图表数据。

## Docker 与 Compose

```bash
# 仓库根目录
docker compose --profile core up -d --build
scripts/healthcheck core
```

- `frontend/Dockerfile` 多阶段构建：`node:24-alpine` 构建 → `nginx:1.27-alpine` 提供 `dist/`。
- 可通过 `docker build --build-arg NPM_REGISTRY=https://registry.npmmirror.com ...` 覆盖 npm 源；根 Compose 无需修改。
- `frontend/nginx.conf` 配置 SPA history fallback，`/ops/...` 等深链接刷新不会 404；根网关 Nginx 继续负责 `/api/**` 路由。
- 容器健康检查请求 `/`；前端镜像不依赖 `../specs`（生成文件已提交）。

## 明确不包含（T04 边界）

- 不写真实业务接口逻辑、不伪造业务数据、不宣称 G-13 已完成。
- 不接真实登录/刷新后端（T06）、不接真实 Run/SSE 后端（T21/T24）、不实现业务审批/下单/秒杀等页面逻辑。
- 不引入 Playwright E2E（T29 负责）。
