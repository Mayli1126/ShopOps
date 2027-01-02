import type { RouteAccess, StoreRole } from '@/types';

export type RouteGroup = 'auth' | 'mall' | 'consumer' | 'ops';

export interface RouteSpec {
  path: string;
  title: string;
  description: string;
  group: RouteGroup;
  access: RouteAccess;
  nav?: boolean;
  navGroup?: string;
}

const ALL_STORE_ROLES: StoreRole[] = ['STORE_ADMIN', 'OPS', 'CS', 'APPROVER'];
const OPS_READ_ROLES: StoreRole[] = ['STORE_ADMIN', 'OPS', 'APPROVER'];
const STORE_ACCESS: RouteAccess = { kind: 'store', roles: ALL_STORE_ROLES };
const OPS_READ_ACCESS: RouteAccess = { kind: 'store', roles: OPS_READ_ROLES };
const STORE_OR_PLATFORM_ACCESS: RouteAccess = {
  kind: 'storeOrPlatform',
  storeRoles: ALL_STORE_ROLES,
};
const PLATFORM_ACCESS: RouteAccess = { kind: 'platform' };
const AUTHENTICATED_NON_PLATFORM_ACCESS: RouteAccess = { kind: 'authenticatedNonPlatform' };

function authRoute(path: string, title: string, description: string): RouteSpec {
  return { path, title, description, group: 'auth', access: { kind: 'public' } };
}

function mallRoute(path: string, title: string, description: string): RouteSpec {
  return { path, title, description, group: 'mall', access: { kind: 'public' }, nav: true, navGroup: '商城' };
}

function consumerRoute(path: string, title: string, description: string): RouteSpec {
  return {
    path,
    title,
    description,
    group: 'consumer',
    access: { kind: 'authenticated' },
    nav: false,
  };
}

function opsRoute(
  path: string,
  title: string,
  description: string,
  access: RouteAccess,
  nav = false,
  navGroup?: string,
): RouteSpec {
  return { path, title, description, group: 'ops', access, nav, navGroup };
}

export const routeSpecs: RouteSpec[] = [
  // Public auth
  authRoute('/login', '登录', '使用 ShopOps 账号登录，支持登录失败与限流提示以及登录后回跳。'),
  authRoute('/register', '注册', '注册消费者账号；注册成功后返回登录页，不自动伪造登录态。'),

  // Public mall
  mallRoute('/', 'ShopOps 商城', '商城首页：店铺/类目入口与已上架商品分页列表，默认首个可浏览店铺。'),
  mallRoute('/category/:categoryId', '商品分类', '类目商品列表：按类目查询已上架商品，支持分页与创建时间排序。'),
  mallRoute('/search', '商品搜索', '商品搜索：关键词、类目、店铺筛选与分页排序，筛选状态同步 URL。'),
  mallRoute('/products/:id', '商品详情', '商品详情：展示标题/品牌/描述/卖点/图片/SKU 规格、价格与库存可售状态；下架/不存在不可购买。'),
  mallRoute('/flash-sales', '秒杀活动', '按 store_id 展示可参与秒杀活动（SCHEDULED/ACTIVE/PAUSED 未结束）：活动卡片、时间窗、商品/SKU、秒杀价、剩余库存与限购。'),
  mallRoute('/flash-sales/:activityId', '秒杀详情', '秒杀活动详情与抢购入口：登录用户按限购/剩余库存校验数量，显式幂等键抢购并轮询抢购记录结果（PENDING_ORDER/ORDER_CREATED/PAID/FAILED/EXPIRED/CANCELLED）与订单链接，不伪造成功。'),
  mallRoute('/coupons', '优惠券', '按 store_id 展示可领取 ACTIVE 优惠券（类型/门槛/优惠/有效期/剩余可领/限领），登录用户显式幂等键领取并刷新显示“我的券”。'),

  // Consumer
  consumerRoute('/cart', '购物车', '单店铺购物车：数量/选中/删除、失效与库存提示，金额以后端返回为准。'),
  consumerRoute('/checkout', '结算', '结算页：地址选择、后端金额预览与幂等提交订单；优惠券入口待 T18 接入。'),
  consumerRoute('/addresses', '收货地址', '收货地址管理：本人地址列表、新增/编辑/删除/设默认与手机号校验。'),
  consumerRoute('/orders', '我的订单', '消费者本人订单列表：状态筛选、分页、未支付订单取消与后端 refund_eligible 退款入口。'),
  consumerRoute('/orders/:id', '订单详情', '订单详情：履约/金额/地址/明细、支付与退款/退货售后，支持取消、发货前改址及退款/退货物流操作。'),
  consumerRoute('/my-coupons', '我的优惠券', '本人优惠券分页列表：状态 UNUSED/LOCKED/USED/EXPIRED、过期时间、锁定与使用订单链接；不伪造已领/已用。'),
  consumerRoute('/notifications', '消息通知', '消费者本人通知分页列表与标记已读；仅本人 audience=USER 通知，不替代业务状态。'),
  consumerRoute('/support', '客服支持', '消费者本人客服工单列表、状态/类型展示与创建工单弹窗（order_id 可选、intent 可选、content≤5000）。'),
  consumerRoute('/support/:ticketId', '客服工单', '消费者本人客服工单详情：消息/引用展示与追加消息（≤5000，CLOSED 不可回复，幂等键）。'),

  // Ops overview and agent workspace (prioritized above the fold)
  opsRoute('/ops', '运营概览', '运营端工作台；无店铺时展示创建店铺入口，不展示伪造指标。', AUTHENTICATED_NON_PLATFORM_ACCESS, true, '概览'),
  opsRoute('/ops/agent', 'Agent 任务', '创建智能运营任务、自动路由多专家协作并跟踪运行列表。', STORE_ACCESS, true, 'Agent 与观测'),
  opsRoute('/ops/agent/runs/:runId', 'Agent 任务详情', '实时查看 Agent SSE 事件流、工具轨迹、检查点、审核软警告与审批跳转。', STORE_ACCESS, false, 'Agent 与观测'),
  opsRoute('/ops/knowledge', '知识库', '管理店铺/全局规则文档、发布/归档/重建索引与 RAG 检索测试。', STORE_OR_PLATFORM_ACCESS, true, 'Agent 与观测'),
  opsRoute('/ops/memories', '长期记忆', '管理本店运营偏好与错例复盘记忆（支持乐观锁编辑与软删除）。', STORE_ACCESS, true, 'Agent 与观测'),
  opsRoute('/ops/traces', 'Trace 查询', 'Trace 查询骨架，平台管理员与店铺成员按权限范围查看。', STORE_OR_PLATFORM_ACCESS, true, 'Agent 与观测'),
  opsRoute('/ops/traces/:traceId', 'Trace 详情', 'Trace 详情骨架，待接入脱敏后的模型/工具/审批轨迹。', STORE_OR_PLATFORM_ACCESS, false, 'Agent 与观测'),
  opsRoute('/ops/eval', '评测', '评测批次与报告骨架，仅 PLATFORM_ADMIN 可访问。', PLATFORM_ACCESS, true, 'Agent 与观测'),

  // Ops product/inventory
  opsRoute('/ops/products', '商品管理', '本店商品列表：状态/类目/关键词筛选与分页排序，展示合规/风险/版本/最低价；STORE_ADMIN/OPS 可新建/编辑草稿、合规检查与提交审批提案，CS/APPROVER 只读。', STORE_ACCESS, true, '商品与库存'),
  opsRoute('/ops/products/:id', '商品详情', '商品详情：展示 OpsProductDetail、SKU、当前审批跳转与合规问题/建议、版本历史快照；发布/改价/下架/回滚只创建审批提案不直接执行。', STORE_ACCESS, false, '商品与库存'),
  opsRoute('/ops/inventory', '库存管理', '本店库存列表：展示 on_hand/reserved/locked/available、销量/可售天数/建议补货与预警投影；SKU 详情/侧栏展示策略，STORE_ADMIN/OPS 可编辑策略并提交库存调整/采购审批提案，CS/APPROVER 只读。', STORE_ACCESS, true, '商品与库存'),
  opsRoute('/ops/inventory/alerts', '库存预警', '库存预警列表：状态/类型/SKU 过滤、分页排序与证据展示；STORE_ADMIN/OPS 可确认（OPEN→ACKNOWLEDGED）或人工关闭（原因必填≤255），CLOSED 不再操作。', STORE_ACCESS, true, '商品与库存'),
  opsRoute('/ops/purchase-orders', '采购单', '本店采购单列表：状态/SKU 筛选、分页排序与到货确认（quantity 1..剩余未到、note≤512、幂等键）；STORE_ADMIN/OPS 可操作，CS/APPROVER 只读（同时提供 /ops/procurement 别名）。', STORE_ACCESS, true, '商品与库存'),

  // Ops orders/refunds/support
  opsRoute('/ops/orders', '订单管理', '运营订单列表：本店订单/支付/退款摘要与分页筛选，STORE_ADMIN/OPS 可发货，CS/APPROVER 只读。', STORE_ACCESS, true, '订单与售后'),
  opsRoute('/ops/orders/:id', '订单详情', '运营订单详情：展示订单、支付、退款、评价与物流轨迹；STORE_ADMIN/OPS 可发货并触发 dev/test mock 物流事件。', STORE_ACCESS, false, '订单与售后'),
  opsRoute('/ops/refunds', '退款与退货', '本店退款/退货列表：状态/类型/时间筛选与分页排序；所有店铺角色只读查看，操作按权限在详情页提供。', STORE_ACCESS, true, '订单与售后'),
  opsRoute('/ops/refunds/:id', '退款详情', '退款/退货详情：展示明细、退货单、质检与审批入口；按 D24 角色/状态矩阵执行收到退货、质检与手工关闭，禁止将处理中显示为已退款。', STORE_ACCESS, false, '订单与售后'),
  opsRoute('/ops/support', '客服工单', '本店工单列表：status/priority/intent 过滤与分页排序；STORE_ADMIN/OPS/CS 可发消息/分配/转人工，STORE_ADMIN/OPS/CS/APPROVER 可解决/关闭，CS/APPROVER 其余只读。', STORE_ACCESS, true, '订单与售后'),
  opsRoute('/ops/support/:ticketId', '客服工单详情', '工单详情：消息、引用、运行关联与人工回复/分配/转人工/解决/关闭（按 D16/D26 权限，原因≤512、消息≤5000、幂等键，成功后刷新）。', STORE_ACCESS, false, '订单与售后'),

  // Ops ads/anomalies/marketing
  opsRoute('/ops/ads', '广告分析', '广告活动列表与异常发现 tab：DRAFT 创建、详情/指标/异常、暂停/预算 APPROVAL 提案、PAUSED 人工恢复、目标 ROAS GET/PUT（保留异常证据）；模拟平台上报口径不与订单 GMV 对账，平台管理员不进入。', STORE_ACCESS, true, '营销与异常'),
  opsRoute('/ops/ads/imports', '广告导入', '广告 CSV 上传（固定表头/multipart）、批次列表/详情/错误行、人工 apply（仅 READY、幂等键）与 reject（原因≤512）、审批确认批次跳转审批中心。', STORE_ACCESS, true, '营销与异常'),
  opsRoute('/ops/anomalies', '订单异常', '异常工单列表：status/anomaly_type/risk_level/priority/from/to 过滤与分页排序；STORE_ADMIN/OPS 可触发 scan（202 后刷新），平台管理员拒绝。', STORE_ACCESS, true, '营销与异常'),
  opsRoute('/ops/anomalies/:id', '异常详情', '异常详情：证据/计划/动作；STORE_ADMIN/OPS 可 ack/plan，带原因转人工/关闭，STORE_ADMIN/OPS/CS 可人工执行中风险动作，STORE_ADMIN/OPS 可提交 /api/ops/actions 提案跳审批中心。', STORE_ACCESS, false, '营销与异常'),
  opsRoute('/ops/flash-sales', '秒杀管理', '本店秒杀活动列表：status 过滤/分页排序与创建 DRAFT 草稿；STORE_ADMIN/OPS 可编辑 DRAFT/REJECTED、提交发布/加库存 APPROVAL 提案并直接暂停/恢复/结束，CS/APPROVER 只读，平台管理员不进入。', STORE_ACCESS, true, '营销与异常'),
  opsRoute('/ops/flash-sales/:id', '秒杀详情', '秒杀活动详情：展示 items/剩余/售罄/记录摘要与统计；按 D27 状态矩阵编辑条款、提交发布/加库存审批提案（跳审批中心）与 pause/resume/end 直接端点（REJECTED 编辑后回 DRAFT 再发布）。', STORE_ACCESS, false, '营销与异常'),
  opsRoute('/ops/coupons', '优惠券管理', '本店优惠券列表：status 过滤/分页排序与创建 DRAFT 草稿；STORE_ADMIN/OPS 可编辑 DRAFT/REJECTED、提交发布/增发 APPROVAL 提案并直接暂停/恢复/结束，CS/APPROVER 只读，平台管理员不进入。', STORE_ACCESS, true, '营销与异常'),
  opsRoute('/ops/coupons/:id', '优惠券详情', '优惠券详情：展示规则条款与领取/核销统计摘要；按 D27 状态矩阵编辑条款、提交发布/增发审批提案（跳审批中心）与 pause/resume/end 直接端点（REJECTED 编辑后回 DRAFT 再发布）。', STORE_ACCESS, false, '营销与异常'),

  // Ops approvals/audit/notifications
  opsRoute('/ops/approvals', '审批与确认', '审批/确认列表：按状态/模式/业务类型筛选与分页排序，展示后端授权返回的审批记录，不伪造审批结果。', STORE_ACCESS, true, '审批与审计'),
  opsRoute('/ops/approvals/:id', '审批详情', '审批/确认详情：展示参数/证据/事件时间线/执行结果；按 D16/D21 权限决策并禁自审，平台管理员不进入。', STORE_ACCESS, false, '审批与审计'),
  opsRoute('/ops/audit-logs', '审计日志', '本店审计日志只读查询：biz_type/biz_id/action/actor_type/actor_id/trace_id/from/to 过滤与分页排序；before/after 脱敏展示，平台管理员拒绝。', STORE_ACCESS, true, '审批与审计'),
  opsRoute('/ops/notifications', '内部通知', '本店内部通知（audience=STORE_OPS）分页/状态过滤与标记已读；通知不替代业务状态，平台管理员拒绝。', STORE_ACCESS, true, '审批与审计'),

  // Ops store/member management
  opsRoute('/ops/stores', '店铺管理', '我的店铺列表；已登录非平台用户可创建店铺，STORE_ADMIN 可编辑名称/时区，其余店铺角色只读。', AUTHENTICATED_NON_PLATFORM_ACCESS, true, '店铺与成员'),
  opsRoute('/ops/members', '成员管理', '店铺成员与角色骨架；成员/配置管理仅 STORE_ADMIN 可执行，其余店铺角色只读，平台管理员不进入店铺管理。', STORE_ACCESS, true, '店铺与成员'),
];

export const MALL_ROUTE_SPECS = routeSpecs.filter((spec) => spec.group === 'mall');
export const CONSUMER_ROUTE_SPECS = routeSpecs.filter((spec) => spec.group === 'consumer');
export const OPS_ROUTE_SPECS = routeSpecs.filter((spec) => spec.group === 'ops');
export const AUTH_ROUTE_SPECS = routeSpecs.filter((spec) => spec.group === 'auth');

export function findRouteSpec(path: string): RouteSpec | undefined {
  return routeSpecs.find((spec) => spec.path === path);
}
