import { Button, Card, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { consumerApi } from '@/api/consumer';
import { errorMessage } from '@/api/errors';
import type { Order, OrderStatus } from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import {
  ORDER_STATUS_LABELS,
  canCancelOrder,
  formatDateTime,
  formatPriceCents,
  orderStatusColor,
  orderStatusLabel,
} from './consumerUtils';
import { OrderCancelButton } from './components/OrderCancelButton';
import { OrderPaymentPanel } from './components/OrderPaymentPanel';
import { useConsumerResource } from './useConsumerResource';

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...(Object.keys(ORDER_STATUS_LABELS) as OrderStatus[]).map((status) => ({
    value: status,
    label: ORDER_STATUS_LABELS[status],
  })),
];

function parsePage(value: string | null): number {
  if (!value || !/^\d+$/.test(value)) return 1;
  const parsed = Number(value);
  return Number.isSafeInteger(parsed) && parsed >= 1 ? parsed : 1;
}

function parsePageSize(value: string | null): number {
  if (!value || !/^\d+$/.test(value)) return 20;
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed < 1) return 20;
  return Math.min(parsed, 100);
}

export function OrdersPage() {
  usePageTitle('我的订单 - ShopOps 商城', '查看当前登录用户的订单列表与状态。');
  const [searchParams, setSearchParams] = useSearchParams();
  const status = (searchParams.get('status') ?? '').trim();
  const page = parsePage(searchParams.get('page'));
  const pageSize = parsePageSize(searchParams.get('page_size'));

  const ordersResource = useConsumerResource(
    `orders:${status}:${page}:${pageSize}`,
    (signal) =>
      consumerApi.listOrders(
        {
          status: status || undefined,
          page,
          page_size: pageSize,
          sort: '-created_at',
        },
        { signal },
      ),
  );

  const updateParams = (patch: { status?: string; page?: number }) => {
    const next = new URLSearchParams(searchParams);
    if (patch.status !== undefined) {
      if (patch.status) next.set('status', patch.status);
      else next.delete('status');
      next.delete('page');
    }
    if (patch.page !== undefined) {
      if (patch.page > 1) next.set('page', String(patch.page));
      else next.delete('page');
    }
    setSearchParams(next);
  };

  const orders = ordersResource.data?.items ?? [];
  const total = ordersResource.data?.total ?? 0;

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="orders-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>我的订单</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            仅展示当前登录用户的订单；支付、退款/退货售后入口与订单状态均以后端返回为准。
          </Typography.Paragraph>
        </div>
        <Select
          aria-label="筛选订单状态"
          value={status || ''}
          options={STATUS_OPTIONS}
          onChange={(nextStatus: string) => updateParams({ status: nextStatus })}
          style={{ minWidth: 160 }}
        />
      </div>

      {ordersResource.loading && !ordersResource.data ? (
        <StateView kind="loading" description="正在加载订单列表…" />
      ) : ordersResource.error && !ordersResource.data ? (
        <StateView
          kind="error"
          title="订单列表加载失败"
          description={errorMessage(ordersResource.error)}
          error={ordersResource.error instanceof Error ? ordersResource.error : null}
          onRetry={ordersResource.retry}
        />
      ) : orders.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无订单"
          description={status ? '当前筛选条件下没有订单。' : '还没有提交过订单，去商城逛逛吧。'}
          action={
            <Link to="/">
              <Button type="primary">去商城</Button>
            </Link>
          }
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {orders.map((order) => (
            <OrderListCard
              key={order.id}
              order={order}
              onChanged={ordersResource.retry}
            />
          ))}
        </Space>
      )}

      {total > 0 ? (
        <div style={{ display: 'flex', justifyContent: 'center' }}>
          <Pagination
            current={page}
            pageSize={pageSize}
            total={total}
            showSizeChanger={false}
            showTotal={(count) => `共 ${count} 笔订单`}
            onChange={(nextPage) => updateParams({ page: nextPage })}
          />
        </div>
      ) : null}
    </Space>
  );
}

function OrderListCard({ order, onChanged }: { order: Order; onChanged: () => void }) {
  return (
    <Card size="small" data-testid={`order-card-${order.id}`}>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <Space direction="vertical" size="small">
          <Space wrap>
            <Typography.Text strong>订单号：{order.id}</Typography.Text>
            <Tag color={orderStatusColor(order.status)}>{orderStatusLabel(order.status)}</Tag>
          </Space>
          <Typography.Text type="secondary">
            下单时间：{formatDateTime(order.created_at)}
          </Typography.Text>
          <Typography.Text>应付金额：{formatPriceCents(order.payable_cents)}</Typography.Text>
          {order.refunded_cents && order.refunded_cents > 0 ? (
            <Typography.Text type="secondary">
              已退金额：{formatPriceCents(order.refunded_cents)}
            </Typography.Text>
          ) : null}
        </Space>
        <Space wrap align="start">
          <Link to={`/orders/${order.id}`}>
            <Button type="primary" data-testid={`view-order-${order.id}`}>
              查看详情
            </Button>
          </Link>
          {order.refund_eligible === true ? (
            <Link to={`/orders/${order.id}`}>
              <Button data-testid={`order-refund-entry-${order.id}`}>申请退款</Button>
            </Link>
          ) : null}
          {canCancelOrder(order) ? (
            <OrderCancelButton orderId={order.id} onCancelled={onChanged} />
          ) : null}
        </Space>
      </div>
      <div style={{ marginTop: 12 }}>
        <OrderPaymentPanel order={order} onChanged={onChanged} compact />
      </div>
    </Card>
  );
}
