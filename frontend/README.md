# ShopOps 前端（T04 骨架 + T06-F 认证/店铺/成员 + T07-F 商城目录 + T08-F 消费者交易 + T09-F 支付模拟 + T10-F 物流/评价/发货 + T11-F 审批中心 + T12-F 退款/退货/质检 + T13-F 商品运营 + T14-F 库存/采购 + T15-F 广告 + T16-F 客服/通知 + T17-F 异常/审计 + T18-F 秒杀/优惠券营销）

React 18 + TypeScript + Vite + Ant Design 5 + ECharts 6 + SSE 客户端。已接入真实登录/刷新/退出、店铺管理、成员管理、商城目录、消费者购物车/地址/结算/订单、支付/模拟支付、物流轨迹/确认收货/评价、退款/退货/质检售后、商品运营/合规/版本、库存/预警/采购单、广告活动/指标/导入/异常发现、客服工单/通知、订单异常/审计日志、消费者秒杀/优惠券与运营秒杀/优惠券管理，以及运营端订单管理/发货/模拟物流事件、退款处理与审批中心；补偿等后续业务页面仍为占位/禁用状态，明确标识「待后续接入」，不展示伪造的业务成功数据。

## 环境与命令

要求 Node 24（`>=24 <25`）、pnpm `12.30.1`（`packageManager` 已固定）。

```bash
cd frontend
pnpm install --frozen-lockfile
pnpm test          # Vitest + Testing Library
pnpm build         # tsc --noEmit && vite build
pnpm dev           # Vite 开发服务器，/api 与 /seed 代理到 VITE_DEV_API_TARGET（默认 http://127.0.0.1:80）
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
- 商城公共：`/`、`/category/:categoryId`、`/search`、`/products/:id`、`/flash-sales`、`/flash-sales/:activityId`、`/coupons`（秒杀/优惠券已接入真实页面）
- 消费者：`/cart`、`/checkout`、`/addresses`、`/orders`、`/orders/:id`、`/my-coupons`、`/notifications`、`/support`、`/support/:ticketId`
- 运营端：`/ops` 及商品/库存/采购/订单/退款/广告/客服/异常/营销/审批/审计/通知/Agent/Trace/评测/知识/记忆/店铺/成员 全部子路由；其中 `/ops/products`、`/ops/products/:id`、`/ops/inventory`、`/ops/inventory/alerts`、`/ops/purchase-orders`（兼容 `/ops/procurement` 别名）、`/ops/orders`、`/ops/refunds`、`/ops/ads`、`/ops/ads/imports`、`/ops/support`、`/ops/support/:ticketId`、`/ops/notifications`、`/ops/anomalies`、`/ops/anomalies/:id`、`/ops/audit-logs`、`/ops/flash-sales`、`/ops/flash-sales/:id`、`/ops/coupons`、`/ops/coupons/:id` 与详情已接入真实页面

`src/app/routes.tsx` 使用集中式 `RouteAccess` 元数据与守卫：

- 未登录访问受保护页面跳转 `/login?next=...`
- 按 D16 店铺负责人模型：`STORE_ADMIN` 可进入全部店铺运营页面（商品/库存/广告/客服/异常/营销/审批/Agent/知识/记忆/成员/配置等）；`/ops/eval` 仍仅 `PLATFORM_ADMIN`
- `OPS`/`CS`/`APPROVER` 保留岗位角色授权；平台管理员不进入店铺审批/业务写操作页面，仅系统级 Trace/评测等入口
- 按 D18 店铺/成员边界：`/ops` 与 `/ops/stores` 使用 `authenticatedNonPlatform`，允许已登录非平台用户（含尚无店铺的账号创建店铺）；`/ops/members` 仍要求已选择店铺的店铺成员；平台管理员访问 `/ops`、`/ops/stores`、`/ops/members` 均显示无权限
- `ApprovalActionButtons`（`src/components/approvals/`）按 D16 控制审批/确认按钮：`STORE_ADMIN` 与 `APPROVER` 可审批 `APPROVAL`，但申请人等于当前用户时隐藏并提示“不能审批自己发起的申请”；平台管理员永不显示业务审批操作；`CONFIRMATION` 支持 `STORE_ADMIN`、申请人本人或 action 明确允许的岗位角色
- 前端隐藏无权入口与按钮，最终权限仍由后端接口校验

## 认证与令牌约定（D17 Cookie 会话）

- **访问令牌只存内存**（`src/auth/tokenMemory.ts`），不写入 `localStorage`/`sessionStorage`、不做持久化状态、不打印。
- **刷新令牌只存在于 HttpOnly Cookie** `shopops_refresh_token`（`SameSite=Lax`、`Path=/api/auth`、生产 `Secure`、7 天）；JavaScript 不读取、不写入 Cookie 值，也不使用 `localStorage`/`sessionStorage` 保存刷新令牌。
- `src/auth/refreshStorage.ts` 的默认实现为 `CookieRefreshTokenStorage`；`MemoryRefreshTokenStorage` 仅作为测试替身保留。
- 登录流程：`POST /api/auth/login` → 响应体仅保存内存 `access_token/token_type/expires_in` → `GET /api/auth/me` 校验并映射店铺角色；注册仅调用 `POST /api/auth/register`，不自动登录。
- 启动/刷新页面：`bootstrap()` 先调用 `POST /api/auth/refresh`（请求体为空、无 `Authorization`、`credentials: "include"`）；401 视为未登录；网络/5xx 等暂时失败进入可重试错误态而不是误登出；成功后调用 `/api/auth/me`。
- 401 时单飞调用 refresh（并发请求共享一次），成功后重试原请求一次并复用同一 `Idempotency-Key` 与 `X-Trace-Id`；仅 refresh 返回 401 才清理会话并回到登录页。
- 退出登录：`POST /api/auth/logout`（`credentials: "include"`）清除服务端 Cookie，并始终清理本地内存会话；服务端退出失败时在登录页显示会话可能尚未撤销的警告。
- `/api/auth/me` 的 `stores[].role` 严格校验为 `STORE_ADMIN/OPS/CS/APPROVER`，缺失或非法角色直接丢弃，绝不默认成 `OPS`。
- 只能持久化非敏感的 `shopops:selectedStoreId`；店铺切换会校验成员资格、递增 `storeEpoch`、重挂载店铺作用域页面，后续请求携带新的 `X-Store-Id`。

## 店铺管理与成员管理（T06-F / D18）

- `/ops/stores`：调用 `GET /api/stores` 获取店铺详情，并从 `/api/auth/me` 合并当前角色；无店铺的已登录非平台用户可创建店铺，创建成功后刷新 `/me`、自动选中新店铺并成为 `STORE_ADMIN`/owner（由后端保证）。仅 `STORE_ADMIN` 可编辑名称/时区，其他店铺角色只读；不提供 owner 转让或 owner 修改。
- `/ops/members`：调用 `GET /api/stores/{storeId}/members` 与 `GET /api/stores/{storeId}`；仅 `STORE_ADMIN` 可管理成员，`OPS/CS/APPROVER` 只读，平台管理员不进入。添加成员只接受已有用户 UUID 与单一角色，不做用户搜索/下拉；前端校验 UUID、禁止添加自己、阻止重复成员，并显示后端 `STATE_CONFLICT` 等错误。
- 成员保护：店铺 owner 不可转让、移除或降级；至少保留一个启用中的 `STORE_ADMIN`（前端在已加载全量成员时禁用按钮，后端最终校验并返回 409 `STATE_CONFLICT`）；成员列表未全部加载时提示以后端校验为准。
- 移除成员为同步软禁用：`DELETE` 返回 `OperationAccepted`，成功后刷新成员列表与 `/api/auth/me`；禁用/启用/改角色通过 `PATCH` 提交单一 `role` 或 `status`。
- 写操作使用 `useIdempotentAction` 复用 UUIDv7 `Idempotency-Key`，不自动重试结果不确定的网络写请求；确定失败/成功后按新逻辑操作生成新 key。

### Vite 开发代理与同源校验

- Vite 代理使用 `changeOrigin: false`，不会改写浏览器发出的 `Origin`/`Referer`；后端 `SameOriginGuard` 按 `CORS_ALLOW_ORIGINS` 精确校验来源。
- 通过网关 `http://localhost` 访问时同源校验自然通过；若直接使用 Vite 开发服务器（`http://localhost:5173`），后端需配置 `CORS_ALLOW_ORIGINS=http://localhost:5173`（默认仅含 `http://localhost,http://127.0.0.1`），不得通过放宽后端校验或伪造 Origin 绕过。

## 商城商品目录（T07-F / D19）

- 数据接口：`GET /api/mall/stores`（分页）、`GET /api/mall/categories`（平铺 ACTIVE 类目）、`GET /api/mall/products`（`store_id/category_id/keyword/page/page_size/sort`，排序白名单仅 `created_at`/`-created_at`）、`GET /api/mall/products/{id}`。
- 公共目录请求使用 `auth: false` 与 `storeScoped: false`，不携带 `Authorization`/`X-Store-Id`；响应继续走统一 envelope 与错误目录。
- `/` 首页：默认使用首个可浏览店铺，URL `store_id` 优先；类目按 `parent_id/sort_no` 组树；商品分页使用 URL 参数；秒杀/优惠券仅通用入口占位（待 T15/T18）。
- `/category/:categoryId`：类目商品分页与 `created_at` 排序，参数写入 URL。
- `/search`：关键词/类目/店铺/分页/排序均以 URL 为唯一状态源，筛选变更重置 `page=1`，支持重置、空态、错误重试；筛选元数据失败不阻塞商品结果。
- `/products/:id`：展示标题/品牌/描述/卖点/图片、SKU 规格/价格/`available` 库存状态；不展示成本或其他内部字段；`PRODUCT_NOT_ONLINE`/`NOT_FOUND` 与 200 非 `ONLINE` 均显示不可购买状态；图片为空或加载失败显示占位图；加购/立即购买按钮仅禁用占位并标注“待 T08 接入”。
- 页面通过 `usePageTitle` 设置 `document.title` 与 `meta description`，提供 SPA 基础 SEO；不实现 SSR/Open Graph。
- 种子商品图片保持 `/seed/placeholders/*.svg` 原路径；生产/网关由 `/seed/` 代理处理后端，Vite dev 已增加 `/seed` 代理；图片加载失败时使用内联占位。

## 消费者购物车/地址/结算/订单（T08-F / D20）

- `/cart?store_id=`：按 URL 店铺上下文加载单店铺购物车（无 `store_id` 显示店铺选择器，不本地持久化）；数量增减、选中/取消、删除后刷新；失效/库存不足/跨店提示；金额仅展示后端 `total_item_cents/selected_amount_cents`，不前端自算；无有效选中项禁用结算。
- `/addresses`：本人地址列表/新增/编辑/删除（确认）/设为默认；手机号 trim 后按 `^1[3-9]\d{9}$` 校验；只操作后端返回的本人地址。
- `/checkout?store_id=&address_id=`：地址必选、无地址提示新增；优惠券仅 T18 占位且不发送 `coupon_id`；`POST /api/mall/checkout/preview` 展示后端 `total_item_cents/discount_cents/freight_cents/payable_cents` 与 `CheckoutPreviewItem`；提交 `POST /api/mall/orders` 显式传 `cart_item_ids`，使用 `useIdempotentAction` + UUIDv7 `Idempotency-Key` 防重复并复用失败 key；成功后跳 `/orders/:id`。
- `/orders` / `/orders/:id`：仅展示当前登录用户本人订单（服务端强制）；列表含状态筛选/分页但摘要不含 items/payments/refunds，退款入口仅在后端 `refund_eligible === true` 时展示并跳转订单详情；详情含明细、地址快照、金额汇总、支付记录与退款/退货售后区块；`PENDING_PAYMENT` 可取消（幂等确认）；`PENDING_PAYMENT/PAID` 未发货可改址，已发货/终态隐藏，409/422 错误可读展示；支付见 T09-F、物流/评价见 T10-F、退款/退货见 T12-F。
- 商品详情页加购：登录用户调用真实 `POST /api/mall/cart/items`（下架/缺货禁用，M-01 下架商品不显示加购）；未登录跳 `/login?next=/products/<id>`；“立即购买”保持禁用占位“待后续接入”。
- 购物车角标：`cartStore` 统计当前 URL/最近操作店铺的**有效条目数量合计**（`valid !== false` 的 `quantity` 求和）；无店铺上下文不请求/不显示，加购/购物车操作/订单成功后刷新；消费接口 `storeScoped: false`、按契约传 `store_id`，不发送 `X-Store-Id`。
- 支付、物流/评价、退款/退货/质检已分别在 T09-F、T10-F、T12-F 接入；不伪造支付/退款成功。

## 物流/确认收货/评价/发货（T10-F / D23）

- API：`src/api/logistics.ts`（消费者 `GET /orders/{id}/logistics`、`POST /orders/{id}/confirm-receipt`、`POST /orders/{id}/reviews`，均 `storeScoped:false`）与 `src/api/opsOrders.ts`（运营 `GET /ops/orders`、详情、`POST /ops/orders/{id}/ship`、`GET /ops/orders/{id}/logistics`、`POST /ops/orders/{id}/logistics/mock-event`，均 `storeScoped:true`/`X-Store-Id`）；写操作使用显式 UUIDv7 `Idempotency-Key`。
- 消费者订单详情：
  - 仅 `SHIPPED/DELIVERED/COMPLETED` 请求物流；`PAID` 显示“待商家发货”，`PENDING_PAYMENT/CANCELLED` 不拉取物流；404 显示“暂无物流信息”；展示 `tracking_no/carrier/status/shipped_at/delivered_at` 及按 `event_time ASC, id ASC` 排序的轨迹时间线；消费者端不显示 mock 物流按钮。
  - `SHIPPED/DELIVERED` 显示“确认收货”（二次确认、`useIdempotentAction`、成功后重新 GET 订单/物流/评价，`COMPLETED` 不显示按钮）；`STATE_CONFLICT` 等错误走 errorCatalog。
  - `COMPLETED` 显示评价入口；`Order.reviews` 展示已有评价并按 `order_item_id` 禁用已评价明细；评价表单 `order_item_id/rating 1..5/content≤2000/images≤9 个安全 URL≤1024`；同一明细重复/未完成评价由后端 `STATE_CONFLICT` 等返回并展示；不伪造评价。
- 运营端 `/ops/orders` 与 `/ops/orders/:id`：真实列表/详情（`X-Store-Id`，URL 状态 `status/risk_level/page/page_size/sort`，排序仅 `created_at`）；展示支付/退款/评价/物流摘要，手机号 UI 掩码；仅 `STORE_ADMIN/OPS` 可发货（`canWriteStoreBusiness(role, platformRole, ['OPS'])`），CS/APPROVER 只读，平台管理员不进入；`PAID` 且无 `has_active_refund` 显示发货弹窗（`carrier` 可选 trim≤64，空发送 `{}`），`REFUND_IN_PROGRESS`/`STATE_CONFLICT` 错误展示并刷新；发货成功后重新 GET 订单/物流/列表。
- 模拟物流：仅当运营端物流 `mock_logistics.available === true` 且当前角色可发货时显示后端声明的 `event_codes` 按钮（`PICKED_UP/IN_TRANSIT/OUT_FOR_DELIVERY/DELIVERED/EXCEPTION`），仅调用 typed `/api/ops/orders/{id}/logistics/mock-event`，绝不直接调用 `/api/callbacks/logistics/{provider}`、不构造签名、不展示 secret/签名/raw body；同步触发后刷新订单/物流。
- 安全展示：不展示 `external_event_id`/`callback_id`/签名/secret；评价内容纯文本渲染、不执行 HTML、图片仅安全 URL（拒绝 `javascript:`/`data:` 等）；不写 localStorage/sessionStorage。

## 支付与模拟支付（T09-F / D22）

- API：`src/api/payments.ts` 封装 `POST /api/mall/orders/{id}/pay`（body 为空 `{}`，后端默认 `MOCK` 渠道，显式 `Idempotency-Key`、无 `X-Store-Id`）与 `POST /api/mall/orders/{id}/pay/mock-callback`（body `{outcome: "SUCCESS" | "FAILED"}`，显式 `Idempotency-Key`）；前端绝不直接调用 `/api/callbacks/payments/{provider}`，不构造签名、不读取/保存/展示任何 secret/签名/回调头。
- `/orders/:id` 与 `/orders` 共用 `OrderPaymentPanel`：展示最新支付（来自 `Order.latest_payment`，详情同时展示 `payments` 安全字段）状态、金额、尝试次数、截止时间、渠道与支付时间；`PENDING_PAYMENT` 且未过 `payment_deadline_at` 显示“去支付/重新支付”；`FAILED`/`TIMEOUT` 未过期显示“重新支付”；`PENDING` 等待回调；`SUCCEEDED` 但订单仍未支付显示刷新提示；过期显示超时提示；`PAID`/`SHIPPED`/`DELIVERED`/`COMPLETED`/`CANCELLED` 均不显示支付/模拟按钮。
- 模拟支付按钮仅在 `latest_payment.mock_payment.available === true`、订单 `PENDING_PAYMENT`、当前支付 `PENDING` 且未过期时显示后端声明的 `SUCCESS`/`FAILED` 按钮；不基于前端环境变量猜测，不提供模拟超时按钮（超时由截止时间/后端扫描驱动）。
- 支付发起与模拟触发分别使用 `useIdempotentAction`：防双击、失败重试复用 UUIDv7 key、成功后新 key；同步触发后重新 GET 订单详情/列表确认，不乐观伪造支付成功；`PAYMENT_TIMEOUT` 等冲突错误刷新订单并展示 errorCatalog 文案。
- 安全展示边界：只展示 `status/amount_cents/attempt_no/paid_at/channel/mock_payment.available/outcomes` 等安全字段；不展示 `callback_id`、`external_payment_no`、任何 secret/签名/raw body；不写 localStorage/sessionStorage。退款/退货/质检见 T12-F 章节。

## 审批与确认中心（T11-F / D21）

- `/ops/approvals`：真实接入 `GET /api/ops/approvals`（`X-Store-Id`，`status/mode/biz_type/page/page_size/sort`，排序白名单仅 `created_at`，默认 `-created_at`）；URL 为筛选/分页/排序状态源，筛选变更重置 `page=1`；展示模式/动作/摘要/申请人显示名（缺失回退 UUID）/状态/风险/过期时间/Agent run；加载/空/错误重试/无权限状态完整；平台管理员继续由 `STORE_ACCESS` 拒绝，不进入审批页面。
- `/ops/approvals/:id`：独立加载详情与事件（`GET /api/ops/approvals/{id}`、`/events` 按 `page_size=100` 翻页拉取，固定 `created_at ASC, id ASC`）；展示参数、证据、执行结果（结构化只读）、事件时间线、执行失败原因/尝试次数/consumed_at；不提供参数编辑入口。
- D16/D21 决策矩阵：`APPROVAL` 仅非申请人 `STORE_ADMIN`/`APPROVER` 在 `PENDING` 显示批准/拒绝/要求修改；申请人显示“不能审批自己发起的申请”且可取消；`CONFIRMATION` 任一 active 本店成员（含申请人）在 `PENDING` 显示确认/拒绝/要求修改；取消仅申请人（当前用户）在 `PENDING`/`APPROVED` 显示；终态隐藏全部操作。所有决策弹窗二次确认/原因必填（trim，≤1024），使用 `useIdempotentAction` 防双击并复用 UUIDv7 `Idempotency-Key`；成功后重新 GET 详情/事件，不乐观更新；200 但 `EXECUTION_FAILED`/`executed=false` 以后端详情为准。
- 错误处理：`STATE_CONFLICT`、`APPROVAL_PARAMS_CHANGED`、`APPROVAL_EXPIRED`、`APPROVAL_CONSUMED`、`SELF_APPROVAL_FORBIDDEN`、`IDEMPOTENCY_CONFLICT`、`REQUEST_IN_PROGRESS` 等走 `errorCatalog` 文案；不伪造成功。
- 脱敏：后端脱敏基础上，前端递归防线对含 `password/passwd/secret/token/authorization/cookie/api_key/access_key/private_key/prompt` 的键显示 `[已脱敏]`，对含 `phone/mobile/tel/email/id_card/recipient/address` 的键及自由文本手机号/邮箱做掩码；不展示 `request_key`、原始密钥/Token/隐藏 Prompt/完整 PII。

## 退款/退货/质检/补偿边界（T12-F / D24）

- API：`src/api/refunds.ts` 封装消费者 `POST /api/mall/orders/{id}/refund-requests`、`GET /api/mall/refunds/{id}`、`POST /api/mall/refunds/{id}/cancel`、`POST /api/mall/refunds/{id}/return-shipment`（`storeScoped:false`），以及运营 `GET /api/ops/refunds`、`GET /api/ops/refunds/{id}`、`POST /api/ops/refunds/{id}/return-received`、`POST /api/ops/refunds/{id}/inspection`、`POST /api/ops/refunds/{id}/manual-close`（`storeScoped:true`/`X-Store-Id`）。六个写接口全部显式传 UUIDv7 `Idempotency-Key`，使用 `useIdempotentAction` 防双击、失败重试复用同一 key、成功后新 key，成功后重新 GET 权威状态，不乐观更新。
- 消费者订单详情 `OrderRefundsSection`：退款入口与可退信息完全依据后端 `refund_eligible/refundable_cents/refundable_items/refund_window_ends_at`，不从订单状态推断资格；申请弹窗仅允许 `REFUND_ONLY`（选择后端返回的全部可退明细）与 `RETURN_REFUND`（可勾选明细），`reason_code` 必填、`reason_text` trim≤512，金额只读展示由后端计算，不提交前端金额；取消仅 `PENDING_APPROVAL` 或 `AWAITING_RETURN` 且退货单 `CREATED`；提交退货物流仅 `AWAITING_RETURN` 且退货单 `CREATED`，`tracking_no` trim 1..128；`INSPECTING/REFUNDING` 只读，终态无操作；展示退款状态/类型/原因/金额/明细/退货单/质检/失败原因，不展示 `payment_refund_no`/`external_refund_no`；所有操作后刷新订单详情。
- 运营端 `/ops/refunds`：URL 状态 `status/refund_type/from/to/page/page_size/sort`（status/refund_type 仅枚举值，sort 白名单仅 `created_at`，默认 `-created_at`，`page_size≤100`）；仅展示当前店铺退款，所有 active 店铺角色可只读查看，平台管理员显示无权限且不请求；卡片展示状态/类型/金额/原因/退货进度/创建时间，仅当 `approval_id` 存在时提供 `/ops/approvals/{approvalId}` “查看审批”链接。
- 运营端 `/ops/refunds/:id`：展示基本信息、金额与结果、退款明细、退货单、质检备注与失败原因；内部支付/退款单号不展示。D24 操作矩阵：`return-received` 仅退款 `AWAITING_RETURN` 且退货单 `CREATED/IN_TRANSIT`，角色 `STORE_ADMIN/OPS/CS`；`inspection` 仅退款与退货单均 `INSPECTING`，角色 `STORE_ADMIN/OPS`，备注必填 1..2000 字符、证据可选 JSON 对象（拒绝数组/非法 JSON）；`manual-close` 仅退款 `REFUNDING/FAILED`，角色 `STORE_ADMIN/OPS/APPROVER`，原因必填 trim≤512；CS/APPROVER 其余状态只读，平台管理员不可进入；冲突错误展示 errorCatalog 文案并保留当前操作以支持同 key 重试。
- T12-F 模块不提供补偿申请表单、不调用 `/api/ops/actions`；退款详情的审批入口仅为跳转 `/ops/approvals/{approvalId}`。不实现 T13+ 真实退款通道与后续业务。

## 商品运营（T13-F / D25）

- API：`src/api/opsProducts.ts` 封装 `GET/POST /api/ops/products`、`GET/PUT /api/ops/products/{id}`、`POST /api/ops/products/{id}/compliance`、`GET /api/ops/products/{id}/versions`；`src/api/opsActions.ts` 封装 `POST /api/ops/actions`（均 `storeScoped:true`/`X-Store-Id`，写操作显式 UUIDv7 `Idempotency-Key`）。
- `/ops/products`：URL 状态 `status/category_id/keyword/page/page_size/sort`（sort 白名单仅 `created_at`，默认 `-created_at`）；展示状态/合规/风险/版本/最低价/创建时间；`STORE_ADMIN/OPS` 可新建草稿（`POST /api/ops/products`，表单校验 SPU/类目 UUID/标题/SKU 编码/价格成本非负/规格 JSON/安全图片 URL，元转分）与编辑草稿（加载详情后 `PUT`，携带 `expected_version`），`CS/APPROVER` 只读，平台管理员不进入；`PUBLISHING/ONLINE/DELETED` 隐藏编辑入口。
- `/ops/products/:id`：展示 `OpsProductDetail`、SKU、当前审批跳转 `/ops/approvals/{id}`、合规检查结果（issues 的 severity/field/message/suggestion）与版本历史（`version_no DESC`，快照/合规/来源）；`STORE_ADMIN/OPS` 可编辑草稿（仅 DRAFT/PENDING_REVIEW/APPROVED/REJECTED/OFFLINE/PUBLISH_FAILED）、触发合规检查（POST compliance）并通过 `POST /api/ops/actions` 提交 `PUBLISH_PRODUCT`（需合规 PASS）/`UPDATE_PRODUCT_PRICE`（仅 ONLINE，`sku_prices` 对象为变更 SKU 分价）/`OFFLINE_PRODUCT`（仅 ONLINE）/`ROLLBACK_PRODUCT_VERSION`（ONLINE/OFFLINE，`target_version_no`）审批提案；不直接执行发布/改价/下架/回滚，成功后刷新并提示审批链接。
- 所有写操作使用 `useIdempotentAction` 防双击、失败保留同 key 重试、成功后刷新，不乐观更新；错误走 errorCatalog，不展示堆栈/密钥/PII。

## 库存/预警/采购（T14-F / D25）

- API：`src/api/opsInventory.ts` 封装库存列表/详情、预警列表/ack/close、策略列表/更新、采购单列表/到货确认（均 `X-Store-Id`；到货确认显式 `Idempotency-Key`）；`/ops/procurement` 复用采购单页面。
- `/ops/inventory`：URL 状态 `status`（预警类型投影筛选）/`sku_id/page/page_size/sort`；展示 `on_hand/reserved/locked/available`、销量/可售天数/建议补货与有效预警投影；SKU 详情侧栏加载库存与策略，`STORE_ADMIN/OPS` 可编辑策略（六字段非负整数、携带 `expected_version`，保存后重新 GET 库存与策略）并提交 `ADJUST_INVENTORY`（`sku_id/delta/reason`）与 `CREATE_PURCHASE_ORDER`（`sku_id/quantity/supplier/expected_at`）审批提案；`CS/APPROVER` 只读，平台管理员不进入。
- `/ops/inventory/alerts`：URL 状态 `status/alert_type/sku_id/page/page_size/sort`；展示预警状态/类型/严重度/证据 JSON 与关闭信息；仅 `STORE_ADMIN/OPS` 可操作：`OPEN→ACKNOWLEDGED` 确认、`OPEN/ACKNOWLEDGED→CLOSED` 人工关闭（原因 trim 必填≤255），`CLOSED` 不再显示操作；写操作使用幂等 key，成功后刷新。
- `/ops/purchase-orders`：URL 状态 `status/sku_id/page/page_size/sort`；展示状态、供应商、预计到货、采购/已收/剩余数量与审批链接；仅 `STORE_ADMIN/OPS` 可对 `ORDERED/PARTIALLY_RECEIVED` 执行到货确认（quantity 必须为 `1..剩余未到` 整数、note 可选≤512、显式 `Idempotency-Key`），成功后重新 GET 刷新状态；`CS/APPROVER` 只读，平台管理员不进入。

## 广告与导入（T15-F / D26）

- API：`src/api/ads.ts` 封装 `/api/ops/ad-campaigns` 列表/创建/详情/resume/target GET/PUT、`/api/ops/ads/performance`、`/api/ops/ads/anomalies`、`/api/ops/ads/imports` 上传（multipart file+import_mode）/列表/详情/apply/reject（均 `X-Store-Id`，写操作显式 UUIDv7 `Idempotency-Key`）。
- `/ops/ads`：活动列表 URL 状态 `status/product_id/page/page_size/sort`，展示名称/商品/状态/预算/目标 ROAS/开始结束时间/版本与审批链接；`STORE_ADMIN/OPS` 可创建 DRAFT 草稿（商品选择、名称、预算元转分、target_roas 可选、start_at 必填、end_at 可选并校验 ISO/顺序）；活动详情抽屉展示目标 ROAS 配置（GET target）、指标查询（from/to/product_id/metrics，展示 CTR/CPC/CVR/ROAS 及分母为 0 的 null 与 `NO_IMPRESSIONS/NO_CLICKS/NO_SPEND` 标记，标注模拟平台上报口径不伪造归因）、活动异常发现（证据脱敏）；暂停/预算调整仅通过 `POST /api/ops/actions` 创建 `PAUSE_AD_CAMPAIGN`/`UPDATE_AD_CAMPAIGN_BUDGET` APPROVAL 提案并展示审批链接，PAUSED→ACTIVE 人工恢复调用 resume POST（幂等 key、失败同 key 重试、成功后刷新），目标 ROAS PUT 直接保存并提示已生成异常保留当时证据；CS/APPROVER 只读，平台管理员不进入。
- `/ops/ads` 异常发现 tab：过滤 `campaign_id/status/anomaly_type` 与分页/sort，展示严重级别与脱敏证据。`/ops/ads/imports`：CSV 上传弹窗提示固定表头与三种 import_mode，批次列表/详情/错误行，仅 `READY` 可人工 apply（显式 Idempotency-Key，按模式展示 applied/skipped 结果并刷新），`READY/CONFIRM_PENDING` 可 reject（原因必填≤512），`CONFIRM_PENDING` 或携带 approval_id 的批次显示审批中心链接；CS/APPROVER 只读，平台管理员不进入。

## 客服工单与通知（T16-F / D26）

- API：`src/api/support.ts` 与 `src/api/notifications.ts` 封装消费者 `/api/mall/support/tickets` 列表/创建/详情/追加消息、`/api/mall/notifications` 列表/已读（`storeScoped:false`），以及运营 `/api/ops/support/tickets` 列表/详情/人工消息/assign/transfer/resolve/close、`/api/ops/notifications` 列表/已读（`storeScoped:true`/`X-Store-Id`）。
- 消费者 `/support`：本人工单分页列表与创建弹窗（order_id 可选 UUID、intent 可选枚举、content trim 必填≤5000，幂等 key，成功后刷新并给出详情链接）；`/support/:ticketId`：详情/消息/引用（引用 JSON 脱敏展示）、追加消息≤5000（仅非 CLOSED，显式幂等 key、失败同 key 重试、成功后刷新）；`/notifications`：本人通知分页/状态过滤与幂等标记已读并刷新。
- 运营 `/ops/support`：列表 URL 状态 `status/priority/intent/page/page_size/sort`，所有店铺角色只读查看；详情展示消息/引用/运行关联（`/ops/agent/runs/{id}`）；按 D16/D26 权限显示操作：STORE_ADMIN/OPS/CS 可发人工消息≤5000、assign（成员 UUID）、transfer（原因必填≤512），STORE_ADMIN/OPS/CS/APPROVER 可 resolve（原因可选≤512）与 close（原因必填≤512）；所有写操作防双击/同 key 重试/成功后重新 GET 刷新。
- `/ops/notifications`：本店内部通知（STORE_OPS）分页/状态过滤与标记已读，所有店铺角色可读/已读，平台管理员拒绝。

## 异常工单与审计（T17-F / D26）

- API：`src/api/anomalies.ts` 封装 `/api/ops/order-anomalies` 列表/详情/scan/ack/manual-takeover/close/plan/actions；`src/api/audit.ts` 封装 `/api/ops/audit-logs`（均 `storeScoped:true`）。
- `/ops/anomalies`：URL 状态 `status/anomaly_type/risk_level/priority/from/to/page/page_size/sort`；STORE_ADMIN/OPS 可触发 scan（scope 可选，202 后刷新，幂等 key、失败同 key 重试）；列表卡片展示类型/风险/优先级/状态/范围/订单/发现时间；平台管理员拒绝。
- `/ops/anomalies/:id`：展示证据/计划/动作记录（含审批链接，证据与参数/结果脱敏）；权限矩阵：STORE_ADMIN/OPS 可 ack（仅 OPEN）、保存 plan（仅保存不执行）、带原因转人工与关闭；STORE_ADMIN/OPS/CS 可人工直接执行 `EXPEDITE_WAREHOUSE`/`CONTACT_CUSTOMER`/`MARK_ORDER_RISK`（`POST /order-anomalies/{id}/actions`，视为确认，按 Action Registry 参数并刷新）；STORE_ADMIN/OPS 可走 `POST /api/ops/actions` 创建 CONFIRMATION 动作提案并展示审批中心链接；APPROVER 可带原因转人工/关闭，CS 仅 actions，其余只读，平台管理员拒绝。
- `/ops/audit-logs`：只读查询 `biz_type/biz_id/action/actor_type/actor_id/trace_id/from/to/page/page_size/sort`，before/after JSON 展示前再次脱敏（隐藏密钥/Token、掩码手机号/邮箱），所有店铺角色可读，平台管理员拒绝。

## 秒杀与优惠券营销（T18-F / D27）

- API：`src/api/marketing.ts` 封装消费者 `/api/mall/flash-sales` 列表（公开、按 store_id）、详情/抢购（`POST .../items/{itemId}/grab`，显式幂等键）/抢购记录（`GET .../records/{recordId}`）、`/api/mall/coupons` 列表（公开、按 store_id）/领取（显式幂等键）/`/api/mall/my-coupons`，以及运营 `/api/ops/flash-sales` 与 `/api/ops/coupons` 的列表/创建/详情/编辑/暂停/恢复/结束（均 `storeScoped:true`/`X-Store-Id`，写操作显式 UUIDv7 幂等键）。
- 消费者 `/flash-sales`：按 URL `store_id` 上下文展示后端返回的可参与活动（SCHEDULED/ACTIVE/PAUSED 未结束），无 store_id 时显示店铺选择器；活动卡片展示时间窗、商品/SKU、秒杀价、剩余库存与限购。`/flash-sales/:activityId`：未登录显示登录引导；登录后展示活动商品，仅在服务端状态 ACTIVE 且时间窗内且未售罄时允许抢购，否则展示不可抢购原因；抢购弹窗校验 `1..min(per_user_limit, remaining_stock)`，使用 `useIdempotentAction` 防双击与失败同 key 重试；成功后展示抢购记录并按 `GET /api/mall/flash-sales/records/{recordId}` 轮询/手动刷新，展示 PENDING_ORDER/ORDER_CREATED/PAID/FAILED/EXPIRED/CANCELLED 与订单链接（仅 ORDER_CREATED/PAID 且返回 order_id 时跳订单详情），不伪造抢购成功或订单。
- 消费者 `/coupons`：按 `store_id` 展示 ACTIVE 可领券（类型、门槛、优惠、有效期、剩余可领、每人限领）；未登录引导登录，已登录领取使用显式幂等键、防双击/同 key 重试，成功后刷新并给出“我的券”入口；已领完显示禁用。`/my-coupons`：本人券分页列表，展示 UNUSED/LOCKED/USED/EXPIRED、领取/过期/使用时间及锁定/使用订单链接，不伪造已领/已用。
- 运营 `/ops/flash-sales` 与 `/ops/flash-sales/:id`：列表 status 过滤/分页/sort；STORE_ADMIN/OPS 可创建 DRAFT（SKU 来自库存列表、销售价/活动库存/限购/叠加券、时间窗与重复 SKU 校验），编辑仅 DRAFT/REJECTED（携带 expected_version；REJECTED 保存后提示回 DRAFT），提交发布/加库存通过 `/api/ops/actions` 创建 `PUBLISH_FLASH_SALE`/`INCREASE_FLASH_SALE_STOCK` APPROVAL 提案并展示审批链接；pause/resume/end 按 D27 状态矩阵走直接端点（ACTIVE→PAUSED、PAUSED→ACTIVE、SCHEDULED/ACTIVE/PAUSED→ENDED），幂等 key、失败同 key 重试、成功后刷新；详情展示 items/剩余/售罄与 records/records_summary/stats 摘要，不伪造缺失统计；CS/APPROVER 只读，平台管理员不进入。
- 运营 `/ops/coupons` 与 `/ops/coupons/:id`：列表 status 过滤/分页/sort；STORE_ADMIN/OPS 可创建 DRAFT 与编辑 DRAFT/REJECTED（expected_version；券类型联动校验 AMOUNT_OFF `discount_amount_cents` / PERCENT_OFF `discount_rate_bps` 0..10000 与 max_discount；scope_type PRODUCT_LIST 校验 UUID 列表；claim/use 时间窗校验；编辑时类型/范围/封顶不可改）；发布/增发发行量通过 `/api/ops/actions` 的 `PUBLISH_COUPON`/`INCREASE_COUPON_QUANTITY` APPROVAL 提案并展示审批链接；pause/resume/end 按状态走直接端点；详情展示条款与领取/核销统计摘要（可用字段 + 可选 stats 脱敏展示）；CS/APPROVER 只读，平台管理员不进入。
- 既有 `/ops` 无模拟器/配置占位路由，本轮按范围不新增该类路由；不实现 T20+ Agent/RAG/真实外部平台。

## 请求层

`src/api/client.ts`：

- 解析统一成功/错误 envelope `{code,message,data,details,trace_id,request_id}`。
- 错误码文案来自 `specs/errors/error-codes.json` 生成的 `errorCatalog.ts`；未知错误回退后端 message，不展示堆栈。
- 所有请求携带 `credentials: "include"`；refresh 请求不带 body、`Authorization` 或 `Content-Type`。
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

## 明确不包含（当前边界）

- 不伪造登录成功或业务数据；认证/店铺/成员接口失败时展示真实接口错误与可恢复状态。
- T06-F 只实现认证会话、店铺（名称/时区）与成员管理；T07-F 实现商城目录只读页面（首页/类目/搜索/详情）；T08-F 实现购物车/地址/结算/订单页面与真实加购；T09-F 实现消费者支付/模拟支付交互（不接真实第三方支付、不持有签名 secret）；T10-F 实现消费者物流/确认收货/评价与运营订单/发货/模拟物流事件（不实现补发、真实物流承运商）；T11-F 实现审批/确认中心页面与 D16/D21 决策交互（不实现后端业务执行）；T12-F 实现消费者退款/退货申请与运营退款/退货/质检/手工关闭页面（不实现补偿表单、`/api/ops/actions`、真实退款通道）；T13-F 实现商品运营草稿/合规/版本与发布/改价/下架/回滚审批提案（不直接执行发布或修改线上状态）；T14-F 实现库存/策略/预警确认关闭/采购单到货确认与库存调整/采购审批提案（不直接执行库存调整或创建采购单）；T15-F 实现广告活动草稿/指标/目标 ROAS/导入/异常发现（不接真实广告平台，不伪造归因/GMV 对账）；T16-F 实现消费者与运营客服工单/通知（不替代业务状态、不伪造送达）；T17-F 实现异常工单/扫描/确认/计划/中风险动作/关闭与审计只读脱敏查询；T18-F 实现消费者秒杀/优惠券/我的券与运营秒杀/优惠券管理（发布/加库存/增发走审批提案，暂停/恢复/结束走状态门槛直接端点，不伪造抢购成功/订单/统计）；不实现店铺 owner 转让、其他店铺配置编辑，也不实现 T19/T20+ Agent/RAG 与真实外部平台。
- 不接真实 Run/SSE 后端（T21/T24），不引入 Playwright E2E（T29 负责）。
