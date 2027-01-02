import { useCallback, useMemo, useState } from 'react';
import { DownloadOutlined } from '@ant-design/icons';
import { Button, Card, Pagination, Select, Space, Tag, Typography, message } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { downloadAuthenticatedCsv } from '@/api/exportCsv';
import { opsOrdersApi } from '@/api/opsOrders';
import type { Order, OrderStatus } from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import {
  formatDateTime,
  formatPriceCents,
  latestPaymentSummary,
  ORDER_STATUS_LABELS,
  orderStatusColor,
  orderStatusLabel,
  paymentStatusLabel,
} from '@/pages/consumer/consumerUtils';
import { hasActiveRefund, canShipOrder } from '@/pages/consumer/logisticsUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import {
  OPS_ORDER_SORT_OPTIONS,
  OPS_RISK_LABELS,
  OPS_RISK_LEVELS,
  buildOpsOrdersParams,
  opsRiskColor,
  opsRiskLabel,
  parseOpsOrdersParams,
  type OpsOrdersUrlState,
} from './opsOrderUtils';
import { ShipOrderModal } from './components/ShipOrderModal';

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...(Object.keys(ORDER_STATUS_LABELS) as OrderStatus[]).map((status) => ({
    value: status,
    label: ORDER_STATUS_LABELS[status],
  })),
];
const RISK_OPTIONS = [
  { value: '', label: '全部风险' },
  ...OPS_RISK_LEVELS.map((risk) => ({ value: risk, label: OPS_RISK_LABELS[risk] })),
];

export function OpsOrdersPage() {
  usePageTitle('订单管理 - ShopOps 运营端', '查看本店订单并处理发货。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const canShip = canShipOrder(storeRole, user?.platform_role);
  const [shipOrderId, setShipOrderId] = useState<string | null>(null);

  const state = useMemo(
    () => parseOpsOrdersParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const ordersResource = useConsumerResource(
    platformAdmin
      ? ''
      : `ops-orders:${state.status}:${state.riskLevel}:${state.from}:${state.to}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      opsOrdersApi.list(
        {
          status: state.status || undefined,
          risk_level: state.riskLevel || undefined,
          from: state.from || undefined,
          to: state.to || undefined,
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<OpsOrdersUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: OpsOrdersUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildOpsOrdersParams(next));
    },
    [setSearchParams, state],
  );

  const resetFilters = useCallback(() => {
    setSearchParams(new URLSearchParams());
  }, [setSearchParams]);

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入订单管理"
        description="订单管理属于店铺业务页面，平台管理员不能进入店铺订单操作。"
      />
    );
  }

  if (ordersResource.loading && !ordersResource.data) {
    return <StateView kind="loading" description="正在加载店铺订单…" />;
  }

  if (ordersResource.error && !ordersResource.data) {
    return (
      <StateView
        kind="error"
        title="订单列表加载失败"
        description={errorMessage(ordersResource.error)}
        error={ordersResource.error instanceof Error ? ordersResource.error : null}
        onRetry={ordersResource.retry}
      />
    );
  }

  const orders = ordersResource.data?.items ?? [];
  const total = ordersResource.data?.total ?? 0;
  const hasFilters = Boolean(state.status || state.riskLevel);

  const handleExport = async () => {
    const params = new URLSearchParams();
    if (state.status) params.set('status', state.status);
    if (state.riskLevel) params.set('risk_level', state.riskLevel);
    if (state.sort) params.set('sort', state.sort);
    const suffix = params.toString();
    try {
      await downloadAuthenticatedCsv(
        suffix ? `/api/ops/orders/export?${suffix}` : '/api/ops/orders/export',
        'shopops-orders.csv',
      );
      void message.success('订单 CSV 导出已开始');
    } catch (err) {
      void message.error(errorMessage(err));
    }
  };

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="ops-orders-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap', alignItems: 'flex-start' }}>
        <div>
          <Typography.Title level={2}>订单管理</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            仅展示当前选中店铺的订单；STORE_ADMIN/OPS 可发货，CS/APPROVER 只读。
          </Typography.Paragraph>
        </div>
        <Button icon={<DownloadOutlined />} onClick={() => void handleExport()}>
          导出 CSV
        </Button>
      </div>

      <Space wrap data-testid="ops-order-filters">
        <Select
          aria-label="筛选订单状态"
          value={state.status || ''}
          options={STATUS_OPTIONS}
          onChange={(status: OrderStatus | '') => update({ status })}
          style={{ minWidth: 150 }}
        />
        <Select
          aria-label="筛选风险等级"
          value={state.riskLevel || ''}
          options={RISK_OPTIONS}
          onChange={(riskLevel: OpsOrdersUrlState['riskLevel']) => update({ riskLevel })}
          style={{ minWidth: 140 }}
        />
        <Select
          aria-label="排序方式"
          value={state.sort}
          options={[...OPS_ORDER_SORT_OPTIONS]}
          onChange={(sort: '-created_at' | 'created_at') => update({ sort })}
          style={{ minWidth: 140 }}
        />
        <Button
          onClick={resetFilters}
          disabled={!hasFilters && state.page === 1 && state.sort === '-created_at'}
        >
          重置筛选
        </Button>
      </Space>

      {orders.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无订单"
          description={hasFilters ? '当前筛选条件下没有本店订单。' : '当前店铺暂无订单。'}
          action={
            hasFilters ? (
              <Button type="primary" onClick={resetFilters}>
                清空筛选
              </Button>
            ) : undefined
          }
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {orders.map((order) => (
            <OpsOrderCard
              key={order.id}
              order={order}
              canShip={canShip}
              onShip={() => setShipOrderId(order.id)}
            />
          ))}
        </Space>
      )}

      {total > 0 ? (
        <div style={{ display: 'flex', justifyContent: 'center' }}>
          <Pagination
            current={state.page}
            pageSize={state.pageSize}
            total={total}
            showSizeChanger={false}
            showTotal={(count) => `共 ${count} 笔订单`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}

      {shipOrderId ? (
        <ShipOrderModal
          orderId={shipOrderId}
          onClose={() => setShipOrderId(null)}
          onSuccess={async () => {
            setShipOrderId(null);
            ordersResource.retry();
          }}
          onError={(error) => {
            if (
              isApiError(error) &&
              (error.code === 'REFUND_IN_PROGRESS' || error.code === 'STATE_CONFLICT')
            ) {
              ordersResource.retry();
            }
          }}
        />
      ) : null}
    </Space>
  );
}

function OpsOrderCard({
  order,
  canShip,
  onShip,
}: {
  order: Order;
  canShip: boolean;
  onShip: () => void;
}) {
  const payment = latestPaymentSummary(order);
  const activeRefund = hasActiveRefund(order);
  const showShip = canShip && order.status === 'PAID' && !activeRefund;
  return (
    <Card size="small" data-testid={`ops-order-card-${order.id}`}>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <Space direction="vertical" size="small" style={{ flex: 1, minWidth: 260 }}>
          <Space wrap>
            <Typography.Text strong>订单号：{order.id}</Typography.Text>
            <Tag color={orderStatusColor(order.status)}>{orderStatusLabel(order.status)}</Tag>
            <Tag color={opsRiskColor(order.risk_level)}>{opsRiskLabel(order.risk_level)}</Tag>
            {activeRefund ? <Tag color="red">退款进行中</Tag> : null}
            {!canShip ? <Tag>只读</Tag> : null}
          </Space>
          <Space wrap>
            <Typography.Text>应付金额：{formatPriceCents(order.payable_cents)}</Typography.Text>
            {order.refunded_cents && order.refunded_cents > 0 ? (
              <Typography.Text type="secondary">
                已退金额：{formatPriceCents(order.refunded_cents)}
              </Typography.Text>
            ) : null}
            <Typography.Text type="secondary">
              下单时间：{formatDateTime(order.created_at)}
            </Typography.Text>
          </Space>
          <Space wrap>
            {payment ? (
              <>
                <Typography.Text data-testid={`ops-payment-status-${order.id}`}>
                  支付状态：{paymentStatusLabel(payment.status)}
                </Typography.Text>
                <Typography.Text>支付金额：{formatPriceCents(payment.amount_cents)}</Typography.Text>
                <Typography.Text>尝试次数：{payment.attempt_no}</Typography.Text>
                <Typography.Text type="secondary">
                  支付截止：{formatDateTime(order.payment_deadline_at)}
                </Typography.Text>
              </>
            ) : (
              <Typography.Text type="secondary">尚未发起支付</Typography.Text>
            )}
          </Space>
        </Space>
        <Space wrap align="start">
          <Link to={`/ops/orders/${order.id}`}>
            <Button type="primary" data-testid={`view-ops-order-${order.id}`}>
              查看详情
            </Button>
          </Link>
          {showShip ? (
            <Button data-testid={`ship-order-${order.id}`} onClick={onShip}>
              发货
            </Button>
          ) : null}
          {canShip && order.status === 'PAID' && activeRefund ? (
            <Typography.Text type="secondary">退款进行中，暂不可发货</Typography.Text>
          ) : null}
        </Space>
      </div>
    </Card>
  );
}
